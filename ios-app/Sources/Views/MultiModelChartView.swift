// SPDX-License-Identifier: LGPL-3.0-only
import SwiftUI

/// Precomputed chart scale & geometry inputs so finger scrubbing never rescans all models × hours.
private struct IOSChartPlotModel: Equatable {
    let comparison: Comparison
    let daylight: [Bool]
    let metric: Metric
    let formatter: UnitFormatter
    let labels: TimeLabels
    let scheme: ColorScheme
    let contrast: ColorSchemeContrast
    let focusedModelID: String?
    let axisFontSize: CGFloat
    let hourCount: Int
    let scale: ChartScale
    let leftAxisWidth: CGFloat
    let hasRainOverlay: Bool

    init(
        comparison: Comparison,
        daylight: [Bool],
        metric: Metric,
        formatter: UnitFormatter,
        labels: TimeLabels,
        scheme: ColorScheme,
        contrast: ColorSchemeContrast,
        focusedModelID: String?,
        axisFontSize: CGFloat = 10
    ) {
        self.comparison = comparison
        self.daylight = daylight
        self.metric = metric
        self.formatter = formatter
        self.labels = labels
        self.scheme = scheme
        self.contrast = contrast
        self.focusedModelID = focusedModelID
        self.axisFontSize = axisFontSize

        let count = min(comparison.grid.size, comparison.consensus.count)
        self.hourCount = count

        var values: [Double] = []
        values.reserveCapacity(count * max(comparison.modelIDs.count, 1) + count)
        var anyRain = false
        for h in 0..<count {
            if let env = comparison.consensus[h].envelopes[metric] {
                let lo = formatter.convert(env.min, metric: metric)
                let hi = formatter.convert(env.max, metric: metric)
                if lo.isFinite { values.append(lo) }
                if hi.isFinite { values.append(hi) }
            }
            if metric == .temperature,
               let rain = comparison.consensus[h].envelopes[.rain]?.median,
               rain.isFinite, rain >= 0.1 {
                anyRain = true
            }
            if metric == .wind, let gust = comparison.consensus[h].windGusts?.median, gust.isFinite {
                let conv = formatter.convert(gust, metric: .wind)
                if conv.isFinite { values.append(conv) }
            }
            for id in comparison.modelIDs {
                if let sample = comparison.sample(id, at: h),
                   let raw = ConsensusEngine.sanitizedMetricValue(sample, metric: metric) {
                    let conv = formatter.convert(raw, metric: metric)
                    if conv.isFinite { values.append(conv) }
                }
            }
        }
        self.hasRainOverlay = anyRain

        let minSpan: Double? = (metric == .rain && formatter.precipitation == .inches) ? 0.1 : nil
        let computedScale = ChartScale(values: values, metric: metric, minSpan: minSpan)
        self.scale = computedScale

        let unitChars = formatter.unitLabel(for: metric).count
        let maxChars = max(
            unitChars,
            computedScale.ticks
                .map { UnitFormatter.fixed($0, computedScale.decimals).count }
                .max() ?? 2
        )
        let charWidth = max(6.8, axisFontSize * 0.68)
        self.leftAxisWidth = max(40, ceil(CGFloat(maxChars) * charWidth + 14))
    }

    func plotRect(for size: CGSize) -> CGRect {
        let clampedLeft = min(leftAxisWidth, max(size.width * 0.32, 34))
        let topInset = max(24, ceil(axisFontSize * 2.1 + 3))
        let bottomInset = max(22, ceil(axisFontSize * 1.9 + 4))
        return CGRect(
            x: clampedLeft,
            y: topInset,
            width: max(size.width - clampedLeft - 8, 1),
            height: max(size.height - topInset - bottomInset, 1)
        )
    }
}

/// Custom SwiftUI Canvas multi-model comparison chart with a clean single-row readout ABOVE
/// the plot (never duplicating the ModelChipsBar), night shading bands, midnight weekday rules,
/// Y-axis unit label, and a 1-line compact footer legend.
struct MultiModelChartView: View {
    private enum ScrubAxis {
        case horizontal
        case vertical
    }

    let comparison: Comparison
    let daylight: [Bool]
    let metric: Metric
    let formatter: UnitFormatter
    let labels: TimeLabels
    let horizonLabel: String
    var chartHeight: CGFloat = 222
    @ObservedObject var scrubber: IOSScrubber

    @Environment(\.colorScheme) private var scheme
    @Environment(\.effectiveContrast) private var contrast
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize

    @ScaledMetric(relativeTo: .caption2) private var rawAxisFontSize: CGFloat = 10
    @ScaledMetric(relativeTo: .caption) private var rawFocusedDotSize: CGFloat = 7
    @ScaledMetric(relativeTo: .caption) private var rawFocusedDotGap: CGFloat = 5
    @ScaledMetric(relativeTo: .caption2) private var rawLegendSwatchGap: CGFloat = 4.5
    @ScaledMetric(relativeTo: .caption2) private var rawLegendItemSpacing: CGFloat = 10
    @ScaledMetric(relativeTo: .caption2) private var rawLegendRowSpacing: CGFloat = 4
    @ScaledMetric(relativeTo: .caption2) private var rawLegendLineWidth: CGFloat = 11.5
    @ScaledMetric(relativeTo: .caption2) private var rawLegendLineHeight: CGFloat = 2.2
    @ScaledMetric(relativeTo: .caption2) private var rawLegendSpreadWidth: CGFloat = 10.5
    @ScaledMetric(relativeTo: .caption2) private var rawLegendSpreadHeight: CGFloat = 6.5
    @ScaledMetric(relativeTo: .caption2) private var rawLegendRainWidth: CGFloat = 4.5
    @ScaledMetric(relativeTo: .caption2) private var rawLegendRainHeight: CGFloat = 8.5
    @ScaledMetric(relativeTo: .caption2) private var rawLegendGustStroke: CGFloat = 1.5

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
        let axisFontSize = min(max(rawAxisFontSize, 10), 13.5)
        let model = IOSChartPlotModel(
            comparison: comparison,
            daylight: daylight,
            metric: metric,
            formatter: formatter,
            labels: labels,
            scheme: scheme,
            contrast: contrast,
            focusedModelID: scrubber.focusedModelID,
            axisFontSize: axisFontSize
        )
        if let hour = activeHour {
            VStack(alignment: .leading, spacing: 4) {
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
                .frame(height: chartHeight)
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

                compactFooterLegend(hasRainOverlay: model.hasRainOverlay)
            }
        } else {
            Text("No hourly comparison data available.")
                .font(.footnote)
                .foregroundStyle(.secondary)
                .frame(maxWidth: .infinity, minHeight: 120, alignment: .center)
        }
    }

    // MARK: - Single-Row Readout ABOVE Chart (Consensus + Spread + Focused Delta ONLY)

    private func readoutHeader(hour: Int) -> some View {
        let time = comparison.grid.time(at: hour)
        let consensus = comparison.consensus[hour]
        let env = consensus.envelopes[metric]
        let isScrubbing = scrubber.scrubbedHour != nil
        let secondaryInk = IOSTheme.secondaryInk(scheme, contrast: contrast)
        let accent = IOSTheme.accent(scheme, contrast: contrast)

        let focusedDotSize = min(
            max(rawFocusedDotSize, contrast == .increased ? 8 : 7),
            contrast == .increased ? 15.5 : 14
        )
        let focusedDotGap = min(max(rawFocusedDotGap, 5), 11)

        let focusedBadge: AnyView = {
            if let focusedID = scrubber.focusedModelID,
               let model = WeatherModel.named(focusedID),
               let delta = ConsensusEngine.modelDelta(in: comparison, modelID: focusedID, metric: metric, at: hour) {
                return AnyView(
                    HStack(alignment: .center, spacing: focusedDotGap) {
                        Circle()
                            .fill(model.color(scheme))
                            .frame(width: focusedDotSize, height: focusedDotSize)
                            .accessibilityHidden(true)
                        Text("\(model.shortName) \(formatter.signedDelta(delta, metric: metric).nonBreakingWeatherUnits)")
                            .font(.caption.weight(.semibold))
                            .monospacedDigit()
                            .foregroundStyle(.primary)
                            .lineLimit(1)
                            .minimumScaleFactor(0.85)
                    }
                )
            }
            return AnyView(EmptyView())
        }()

        let timeLeading: AnyView = {
            if isScrubbing {
                // Calm, borderless tappable tabular timestamp so the Hero's 44pt reset pill
                // stays the single reset capsule in the top viewport (zero duplicate pill noise).
                return AnyView(
                    Button {
                        scrubber.scrubbedHour = nil
                    } label: {
                        Text(labels.dayTime(time).nonBreakingWeatherUnits)
                            .font(.footnote.weight(.semibold))
                            .monospacedDigit()
                            .foregroundStyle(accent)
                            .lineLimit(1)
                            .minimumScaleFactor(0.85)
                            .frame(minHeight: 44, alignment: .leading)
                            .contentShape(Rectangle())
                    }
                    .buttonStyle(.plain)
                    .accessibilityLabel("Inspecting \(labels.dayTime(time)). Double-tap to return to now.")
                )
            }
            return AnyView(
                Text("Now · \(labels.time(time).nonBreakingWeatherUnits)")
                    .font(.footnote.weight(.semibold))
                    .foregroundStyle(secondaryInk)
                    .monospacedDigit()
                    .lineLimit(1)
            )
        }()

        let valueGroupSingleLine = Group {
            if let env, env.median.isFinite {
                HStack(alignment: .firstTextBaseline, spacing: 8) {
                    Text(formatter.detailed(env.median, metric: metric).nonBreakingWeatherUnits)
                        .font(.headline.weight(.semibold))
                        .monospacedDigit()
                        .lineLimit(1)
                    if env.count >= 2 && env.spread.isFinite && env.spread > 0.05 {
                        Text(formatter.rangeText(min: env.min, max: env.max, metric: metric).nonBreakingWeatherUnits)
                            .font(.footnote)
                            .foregroundStyle(secondaryInk)
                            .monospacedDigit()
                            .lineLimit(1)
                    }
                }
            }
        }

        let valueGroupAdaptive = Group {
            if let env, env.median.isFinite {
                let medianText = Text(formatter.detailed(env.median, metric: metric).nonBreakingWeatherUnits)
                    .font(.headline.weight(.semibold))
                    .monospacedDigit()
                if env.count >= 2 && env.spread.isFinite && env.spread > 0.05 {
                    let spreadText = Text(formatter.rangeText(min: env.min, max: env.max, metric: metric).nonBreakingWeatherUnits)
                        .font(.footnote)
                        .foregroundStyle(secondaryInk)
                        .monospacedDigit()
                    ViewThatFits(in: .horizontal) {
                        HStack(alignment: .firstTextBaseline, spacing: 8) {
                            medianText.fixedSize(horizontal: true, vertical: false)
                            spreadText.fixedSize(horizontal: true, vertical: false)
                        }
                        VStack(alignment: .leading, spacing: 2) {
                            medianText.fixedSize(horizontal: false, vertical: true)
                            spreadText.fixedSize(horizontal: false, vertical: true)
                        }
                    }
                } else {
                    medianText.fixedSize(horizontal: false, vertical: true)
                }
            }
        }

        let stackedHeader = VStack(alignment: .leading, spacing: 4) {
            ViewThatFits(in: .horizontal) {
                HStack(alignment: .center, spacing: 8) {
                    timeLeading.fixedSize(horizontal: true, vertical: false)
                    Spacer(minLength: 4)
                    focusedBadge.fixedSize(horizontal: true, vertical: false)
                }
                .frame(minHeight: 44)

                VStack(alignment: .leading, spacing: 4) {
                    timeLeading
                    focusedBadge
                }
            }
            valueGroupAdaptive
        }

        return Group {
            if dynamicTypeSize.isAccessibilitySize {
                stackedHeader
            } else {
                ViewThatFits(in: .horizontal) {
                    HStack(alignment: .center, spacing: 8) {
                        timeLeading
                            .fixedSize(horizontal: true, vertical: false)
                        valueGroupSingleLine
                            .fixedSize(horizontal: true, vertical: false)
                        Spacer(minLength: 4)
                        focusedBadge
                            .fixedSize(horizontal: true, vertical: false)
                    }
                    .frame(minHeight: 44)

                    stackedHeader
                }
            }
        }
    }

    // MARK: - 1-Line Compact Footer Legend (Adaptive Wrap at Large Dynamic Type)

    @ViewBuilder
    private func legendKeyItems(hasRainOverlay: Bool) -> some View {
        let ink = scheme == .dark ? Color.white : Color.black
        let spreadFill = scheme == .dark
            ? Color.white.opacity(contrast == .increased ? 0.34 : 0.22)
            : Color.black.opacity(contrast == .increased ? 0.24 : 0.14)
        let secondaryInk = IOSTheme.secondaryInk(scheme, contrast: contrast)

        let swatchGap = min(max(rawLegendSwatchGap, 4.5), 11)
        let lineWidth = min(max(rawLegendLineWidth, 11.5), 24)
        let lineHeight = min(max(rawLegendLineHeight, 2.2), 4.5)
        let spreadWidth = min(max(rawLegendSpreadWidth, 10.5), 22)
        let spreadHeight = min(max(rawLegendSpreadHeight, 6.5), 15)
        let spreadRadius = min(spreadHeight * 0.30, 4)
        let rainWidth = min(max(rawLegendRainWidth, 4.5), 9)
        let rainHeight = min(max(rawLegendRainHeight, 8.5), 20)
        let rainRadius = min(rainWidth * 0.35, 3)
        let gustStroke = min(max(rawLegendGustStroke, 1.5), 3.2)
        let gustDashOn = min(max(rawLegendGustStroke * 2.1, 3.0), 6.5)
        let gustDashOff = min(max(rawLegendGustStroke * 1.4, 2.0), 4.5)

        HStack(alignment: .center, spacing: swatchGap) {
            Capsule()
                .fill(ink)
                .frame(width: lineWidth, height: lineHeight)
            Text("Consensus")
                .lineLimit(1)
                .fixedSize(horizontal: true, vertical: false)
        }
        .fixedSize(horizontal: true, vertical: false)

        HStack(alignment: .center, spacing: swatchGap) {
            RoundedRectangle(cornerRadius: spreadRadius, style: .continuous)
                .fill(spreadFill)
                .frame(width: spreadWidth, height: spreadHeight)
            Text("Spread")
                .lineLimit(1)
                .fixedSize(horizontal: true, vertical: false)
        }
        .fixedSize(horizontal: true, vertical: false)

        if metric == .temperature && hasRainOverlay {
            HStack(alignment: .center, spacing: swatchGap) {
                RoundedRectangle(cornerRadius: rainRadius, style: .continuous)
                    .fill(IOSTheme.rain(scheme, contrast: contrast).opacity(contrast == .increased ? 0.85 : 0.62))
                    .frame(width: rainWidth, height: rainHeight)
                Text("Rain")
                    .lineLimit(1)
                    .fixedSize(horizontal: true, vertical: false)
            }
            .fixedSize(horizontal: true, vertical: false)
        } else if metric == .wind {
            HStack(alignment: .center, spacing: swatchGap) {
                Path { p in
                    let midY = gustStroke / 2
                    p.move(to: CGPoint(x: 0, y: midY))
                    p.addLine(to: CGPoint(x: lineWidth, y: midY))
                }
                .stroke(
                    secondaryInk,
                    style: StrokeStyle(lineWidth: gustStroke, lineCap: .round, dash: [gustDashOn, gustDashOff])
                )
                .frame(width: lineWidth, height: gustStroke)
                Text("Gusts")
                    .lineLimit(1)
                    .fixedSize(horizontal: true, vertical: false)
            }
            .fixedSize(horizontal: true, vertical: false)
        }
    }

    private func compactFooterLegend(hasRainOverlay: Bool) -> some View {
        let metricUnitPart = "\(metric.title), \(formatter.unitLabel(for: metric))"
        let formattedHorizon = horizonLabel.nonBreakingWeatherUnits
        let unitMeta = "\(metricUnitPart) · \(formattedHorizon)"
        let itemSpacing = min(max(rawLegendItemSpacing, 10), 22)
        let rowSpacing = min(max(rawLegendRowSpacing, 4), 10)

        let legendKeys = HStack(alignment: .center, spacing: itemSpacing) {
            legendKeyItems(hasRainOverlay: hasRainOverlay)
        }

        let unitText = Text(unitMeta)
            .monospacedDigit()
            .lineLimit(1)
            .fixedSize(horizontal: true, vertical: false)

        return ViewThatFits(in: .horizontal) {
            HStack(alignment: .center, spacing: itemSpacing) {
                legendKeys
                Spacer(minLength: 8)
                unitText
            }

            VStack(alignment: .leading, spacing: rowSpacing) {
                WrappingFlowLayout(horizontalSpacing: itemSpacing, verticalSpacing: rowSpacing) {
                    legendKeyItems(hasRainOverlay: hasRainOverlay)
                }
                ViewThatFits(in: .horizontal) {
                    HStack(alignment: .firstTextBaseline, spacing: 4) {
                        Text(metricUnitPart)
                            .lineLimit(1)
                            .fixedSize(horizontal: true, vertical: false)
                        Text("·")
                            .accessibilityHidden(true)
                        Text(formattedHorizon)
                            .lineLimit(1)
                            .fixedSize(horizontal: true, vertical: false)
                    }
                    VStack(alignment: .leading, spacing: 1) {
                        Text(metricUnitPart)
                            .fixedSize(horizontal: false, vertical: true)
                        Text(formattedHorizon)
                            .fixedSize(horizontal: false, vertical: true)
                    }
                }
                .monospacedDigit()
            }
        }
        .font(.caption2)
        .foregroundStyle(IOSTheme.secondaryInk(scheme, contrast: contrast))
        .accessibilityHidden(true)
    }

    private func updateScrub(x: CGFloat, width: CGFloat, model: IOSChartPlotModel) {
        guard model.hourCount > 0 else { return }
        if model.hourCount == 1 {
            scrubber.scrubbedHour = 0
            return
        }
        let plot = model.plotRect(for: CGSize(width: max(width, 40), height: 222))
        let frac = min(max((x - plot.minX) / max(plot.width, 1), 0), 1)
        let idx = min(max(Int((frac * CGFloat(model.hourCount - 1)).rounded()), 0), model.hourCount - 1)
        if scrubber.scrubbedHour != idx {
            scrubber.scrubbedHour = idx
        }
    }

    private func accessibilitySummary(for hour: Int) -> String {
        let horizonDesc = hourCount <= 26 ? "selected day" : "next \(hourCount) hours"
        let overview = ChartLayout.chartSummary(
            comparison: comparison,
            metric: metric,
            formatter: formatter,
            labels: labels,
            horizonLabel: horizonDesc,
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
                parts.append("spread \(formatter.rangeText(min: env.min, max: env.max, metric: metric)) across \(env.count) models")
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
        let daylight = model.daylight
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
        let rainColor = IOSTheme.rain(scheme, contrast: contrast)
        let secondaryInk = IOSTheme.secondaryInk(scheme, contrast: contrast)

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

            // 1. Subtle night shading bands (contiguous per night, matching macOS ChartView)
            if !daylight.isEmpty && hourCount > 1 {
                let nightTint = scheme == .dark
                    ? Color.white.opacity(contrast == .increased ? 0.08 : 0.055)
                    : Color.black.opacity(contrast == .increased ? 0.065 : 0.04)
                var nightStart: Int?
                for h in 0..<hourCount {
                    let isNight = h < hourCount - 1 && daylight.indices.contains(h) && !daylight[h]
                    if isNight {
                        if nightStart == nil { nightStart = h }
                    } else if let start = nightStart {
                        let rect = CGRect(
                            x: xPos(start),
                            y: plotRect.minY,
                            width: xPos(h) - xPos(start),
                            height: plotRect.height
                        )
                        context.fill(Path(rect), with: .color(nightTint))
                        nightStart = nil
                    }
                }
                if let start = nightStart {
                    let rect = CGRect(
                        x: xPos(start),
                        y: plotRect.minY,
                        width: plotRect.maxX - xPos(start),
                        height: plotRect.height
                    )
                    context.fill(Path(rect), with: .color(nightTint))
                }
            }

            // 2. Y-axis unit label & horizontal gridlines
            let unitFontSize = max(9.5, model.axisFontSize - 0.5)
            let unitResolved = context.resolve(
                Text(formatter.unitLabel(for: metric))
                    .font(.system(size: unitFontSize, weight: .semibold))
                    .foregroundStyle(secondaryInk)
            )
            context.draw(unitResolved, at: CGPoint(x: plotRect.minX - 6, y: max(8, plotRect.minY * 0.34)), anchor: .trailing)

            for tick in currentScale.ticks where tick.isFinite {
                let y = yPos(tick)
                var line = Path()
                line.move(to: CGPoint(x: plotRect.minX, y: y))
                line.addLine(to: CGPoint(x: plotRect.maxX, y: y))
                context.stroke(line, with: .color(ruleColor), style: StrokeStyle(lineWidth: contrast == .increased ? 0.9 : 0.5, dash: [2, 3]))

                let labelText = UnitFormatter.fixed(tick, currentScale.decimals)
                let resolved = context.resolve(
                    Text(labelText)
                        .font(.system(size: model.axisFontSize, weight: .regular).monospacedDigit())
                        .foregroundStyle(secondaryInk)
                )
                context.draw(resolved, at: CGPoint(x: plotRect.minX - 6, y: y), anchor: .trailing)
            }

            // 3. Vertical midnight weekday rules
            let midnightColor = (scheme == .dark ? Color.white : Color.black)
                .opacity(contrast == .increased ? 0.34 : 0.18)
            if hourCount > 1 {
                for h in 1..<hourCount where labels.hourOfDay(comparison.grid.time(at: h)) == 0 {
                    let mx = xPos(h)
                    var rule = Path()
                    rule.move(to: CGPoint(x: mx, y: plotRect.minY))
                    rule.addLine(to: CGPoint(x: mx, y: plotRect.maxY + 3))
                    context.stroke(rule, with: .color(midnightColor), style: StrokeStyle(lineWidth: contrast == .increased ? 0.85 : 0.6))
                }
            }

            // 4. Rain bars (full plot when metric == .rain, subtle bottom capsules when viewing temperature)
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
                let maxCapsuleHeight = min(CGFloat(20), plotRect.height * 0.26)
                for h in 0..<hourCount {
                    guard let rain = comparison.consensus[h].envelopes[.rain]?.median,
                          rain.isFinite, rain >= 0.1 else { continue }
                    let hFrac = min(max(rain / 5.0, 0), 1.0)
                    let barH = max(3, CGFloat(hFrac) * maxCapsuleHeight)
                    let rect = CGRect(x: xPos(h) - barWidth / 2, y: plotRect.maxY - barH, width: barWidth, height: barH)
                    context.fill(Path(roundedRect: rect, cornerRadius: 1.5), with: .color(rainColor.opacity(0.32)))
                }
            }

            // 5. Spread envelope ribbon (segmented into contiguous runs so interior gaps are never bridged)
            let bandColor = scheme == .dark
                ? Color.white.opacity(contrast == .increased ? 0.13 : 0.085)
                : Color.black.opacity(contrast == .increased ? 0.10 : 0.06)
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

            // 6. Focused model delta ribbon vs consensus
            if let focusedID = focused, let focusedModel = WeatherModel.named(focusedID) {
                let deltaFill = focusedModel.color(scheme).opacity(scheme == .dark ? 0.18 : 0.13)
                var fUpper: [CGPoint] = []
                var fLower: [CGPoint] = []
                func flushDelta() {
                    defer { fUpper.removeAll(keepingCapacity: true); fLower.removeAll(keepingCapacity: true) }
                    guard fUpper.count >= 2 else { return }
                    var p = Path()
                    p.move(to: fUpper[0])
                    for pt in fUpper.dropFirst() { p.addLine(to: pt) }
                    for pt in fLower.reversed() { p.addLine(to: pt) }
                    p.closeSubpath()
                    context.fill(p, with: .color(deltaFill))
                }
                for h in 0..<hourCount {
                    if let sample = comparison.sample(focusedID, at: h),
                       let mRaw = ConsensusEngine.sanitizedMetricValue(sample, metric: metric),
                       let cRaw = comparison.consensus[h].envelopes[metric]?.median,
                       cRaw.isFinite {
                        let mVal = formatter.convert(mRaw, metric: metric)
                        let cVal = formatter.convert(cRaw, metric: metric)
                        if mVal.isFinite && cVal.isFinite {
                            fUpper.append(CGPoint(x: xPos(h), y: yPos(mVal)))
                            fLower.append(CGPoint(x: xPos(h), y: yPos(cVal)))
                            continue
                        }
                    }
                    flushDelta()
                }
                flushDelta()
            }

            // 7. Individual model curves (unfocused 0.70 opacity / 1.25pt; focused 2.2pt)
            for id in comparison.modelIDs {
                guard let weatherModel = WeatherModel.named(id) else { continue }
                let isFocused = focused == id
                let isDimmed = focused != nil && !isFocused
                let baseAlpha: Double = isFocused ? 0.96 : (isDimmed ? 0.18 : 0.70)
                let lineWidth: CGFloat = isFocused ? 2.2 : 1.25

                let segments = Self.buildSegments(count: hourCount, xPos: xPos, yPos: yPos) { h in
                    guard let sample = comparison.sample(id, at: h),
                          let raw = ConsensusEngine.sanitizedMetricValue(sample, metric: metric) else { return nil }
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

            // 8. Wind gusts dashed median overlay (segmented across gaps)
            if metric == .wind {
                let gustSegments = Self.buildSegments(count: hourCount, xPos: xPos, yPos: yPos) { h in
                    guard let g = comparison.consensus[h].windGusts?.median, g.isFinite else { return nil }
                    let conv = formatter.convert(g, metric: .wind)
                    return conv.isFinite ? conv : nil
                }
                let gustColor = secondaryInk.opacity(contrast == .increased ? 0.90 : 0.65)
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

            // 9. Consensus median bold primary ink curve (2.0pt solid, leads visually)
            let consensusSegments = Self.buildSegments(count: hourCount, xPos: xPos, yPos: yPos) { h in
                guard let median = comparison.consensus[h].envelopes[metric]?.median, median.isFinite else { return nil }
                let conv = formatter.convert(median, metric: metric)
                return conv.isFinite ? conv : nil
            }
            let ink = scheme == .dark ? Color.white : Color.black
            for seg in consensusSegments {
                if seg.count >= 2 {
                    let path = Self.smoothPath(seg)
                    context.stroke(path, with: .color(halo.opacity(0.85)), style: StrokeStyle(lineWidth: 4.2, lineCap: .round, lineJoin: .round))
                    context.stroke(path, with: .color(ink), style: StrokeStyle(lineWidth: 2.05, lineCap: .round, lineJoin: .round))
                } else if let pt = seg.first {
                    context.fill(Path(ellipseIn: CGRect(x: pt.x - 5.5, y: pt.y - 5.5, width: 11, height: 11)), with: .color(halo))
                    context.fill(Path(ellipseIn: CGRect(x: pt.x - 3.5, y: pt.y - 3.5, width: 7, height: 7)), with: .color(ink))
                }
            }

            // 10. X-axis labels: midnight weekday dividers first, then Now, then evenly spaced hours
            let labelY = plotRect.maxY + max(12, model.axisFontSize * 1.1)
            if hourCount == 1 {
                let resolved = context.resolve(
                    Text("Now")
                        .font(.system(size: model.axisFontSize, weight: .semibold).monospacedDigit())
                        .foregroundStyle(.secondary)
                )
                context.draw(resolved, at: CGPoint(x: plotRect.midX, y: labelY), anchor: .center)
            } else {
                var occupied: [ClosedRange<CGFloat>] = []
                func drawTimeLabel(_ str: String, at centerX: CGFloat, primary: Bool) {
                    let resolved = context.resolve(
                        Text(str)
                            .font(.system(size: model.axisFontSize, weight: primary ? .semibold : .regular).monospacedDigit())
                            .foregroundStyle(primary ? Color.primary : secondaryInk)
                    )
                    let width = resolved.measure(in: CGSize(width: 120, height: 24)).width
                    let minX = CGFloat(ChartLayout.clampedLabelX(
                        centerX: Double(centerX),
                        labelWidth: Double(width),
                        minX: Double(plotRect.minX),
                        maxX: Double(plotRect.maxX)
                    ))
                    let range = (minX - 5)...(minX + width + 5)
                    if occupied.contains(where: { $0.overlaps(range) }) { return }
                    occupied.append(range)
                    context.draw(resolved, at: CGPoint(x: minX, y: labelY), anchor: .leading)
                }

                // Weekday dividers at local midnight get top priority
                for h in 1..<hourCount where labels.hourOfDay(comparison.grid.time(at: h)) == 0 {
                    drawTimeLabel(labels.weekday(comparison.grid.time(at: h)), at: xPos(h), primary: true)
                }

                // Start label ("Now" or weekday if starting at midnight on 48h horizon)
                let startTime = comparison.grid.time(at: 0)
                let startStr = hourCount > 26 ? "Now" : labels.hour(startTime)
                drawTimeLabel(startStr, at: xPos(0), primary: true)

                // Intermediate hour ticks
                let step = hourCount <= 26 ? 3 : 6
                for h in 1..<hourCount where labels.hourOfDay(comparison.grid.time(at: h)) % step == 0 {
                    if labels.hourOfDay(comparison.grid.time(at: h)) == 0 { continue }
                    drawTimeLabel(labels.hour(comparison.grid.time(at: h)), at: xPos(h), primary: false)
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
            let accent = IOSTheme.accent(model.scheme, contrast: model.contrast)
            let range = max(model.scale.upper - model.scale.lower, 1e-6)
            let halo = IOSTheme.canvasHalo(model.scheme)

            var guide = Path()
            guide.move(to: CGPoint(x: sx, y: plotRect.minY))
            guide.addLine(to: CGPoint(x: sx, y: plotRect.maxY))
            context.stroke(
                guide,
                with: .color(accent.opacity(model.contrast == .increased ? 0.95 : 0.78)),
                lineWidth: model.contrast == .increased ? 1.5 : 1.15
            )

            if let focusedID = model.focusedModelID,
               let focusedModel = WeatherModel.named(focusedID),
               let sample = model.comparison.sample(focusedID, at: scrub),
               let raw = ConsensusEngine.sanitizedMetricValue(sample, metric: model.metric) {
                let display = model.formatter.convert(raw, metric: model.metric)
                if display.isFinite {
                    let norm = min(max((display - model.scale.lower) / range, 0), 1)
                    let fy = plotRect.maxY - CGFloat(norm) * plotRect.height
                    context.fill(Path(ellipseIn: CGRect(x: sx - 5, y: fy - 5, width: 10, height: 10)), with: .color(halo))
                    context.fill(Path(ellipseIn: CGRect(x: sx - 3.25, y: fy - 3.25, width: 6.5, height: 6.5)), with: .color(focusedModel.color(model.scheme)))
                }
            }

            if let median = model.comparison.consensus[scrub].envelopes[model.metric]?.median, median.isFinite {
                let display = model.formatter.convert(median, metric: model.metric)
                if display.isFinite {
                    let norm = min(max((display - model.scale.lower) / range, 0), 1)
                    let sy = plotRect.maxY - CGFloat(norm) * plotRect.height
                    let ink = model.scheme == .dark ? Color.white : Color.black
                    context.fill(Path(ellipseIn: CGRect(x: sx - 6, y: sy - 6, width: 12, height: 12)), with: .color(halo))
                    context.fill(Path(ellipseIn: CGRect(x: sx - 3.75, y: sy - 3.75, width: 7.5, height: 7.5)), with: .color(ink))
                }
            }
        }
        .allowsHitTesting(false)
    }
}
