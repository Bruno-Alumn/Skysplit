// SPDX-License-Identifier: LGPL-3.0-only
import SwiftUI

/// 24-hour Rain Timeline + 7-Day Days Ahead outlook with inline expandable multi-model sparklines.
struct DaysAheadAndRainView: View {
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @ObservedObject var store: IOSWeatherStore

    @Environment(\.colorScheme) private var scheme
    @Environment(\.effectiveContrast) private var contrast
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize
    @Environment(\.layoutDirection) private var layoutDirection
    @ScaledMetric(relativeTo: .footnote) private var scaledDayLabelWidth: CGFloat = 76
    @ScaledMetric(relativeTo: .footnote) private var scaledTempWidth: CGFloat = 42
    @ScaledMetric(relativeTo: .caption) private var scaledRainLabelWidth: CGFloat = 80
    @ScaledMetric(relativeTo: .caption) private var scaledRainBadgeWidth: CGFloat = 46
    @ScaledMetric(relativeTo: .caption) private var rawModelDotSize: CGFloat = 6.0
    @ScaledMetric(relativeTo: .caption) private var rawHCModelDotSize: CGFloat = 7.0
    @ScaledMetric(relativeTo: .caption) private var rawModelDotGap: CGFloat = 5.0

    @State private var containerWidth: CGFloat = 0

    private var stackDayRows: Bool {
        dynamicTypeSize >= .xxLarge || (containerWidth > 0 && containerWidth < 310)
    }

    private var stackRainRows: Bool {
        dynamicTypeSize >= .xxxLarge
    }

    var body: some View {
        VStack(alignment: .leading, spacing: IOSTheme.sectionSpacing) {
            if let rain = store.rainTimeline {
                rainTimelineSection(rain)
                HairlineDivider()
            }
            if !store.days.isEmpty {
                daysAheadSection
            }
        }
        .measureWidth($containerWidth)
    }

    // MARK: - 24h Rain Timeline

    private func rainTimelineSection(_ rain: RainTimeline) -> some View {
        let modelColW = min(scaledRainLabelWidth, 108)
        let secondaryInk = IOSTheme.secondaryInk(scheme, contrast: contrast)
        let titleView = Text("Next 24 Hours · Rain")
            .font(.footnote.weight(.semibold))
            .foregroundStyle(secondaryInk)
            .textCase(.uppercase)
            .tracking(0.5)
            .accessibilityAddTraits(.isHeader)

        let totalsView = Group {
            if let totals = rain.totals24h, totals.medianTotalMm >= 0.05 {
                Text(precipTotalSummary(totals))
                    .font(.caption.weight(.semibold))
                    .monospacedDigit()
                    .foregroundStyle(IOSTheme.rain(scheme, contrast: contrast))
                    .lineLimit(dynamicTypeSize.isAccessibilitySize ? nil : 1)
                    .fixedSize(horizontal: false, vertical: true)
            }
        }

        return VStack(alignment: .leading, spacing: 8) {
            ViewThatFits(in: .horizontal) {
                HStack(alignment: .firstTextBaseline, spacing: 8) {
                    titleView
                        .fixedSize(horizontal: true, vertical: false)
                    Spacer(minLength: 8)
                    totalsView
                        .fixedSize(horizontal: true, vertical: false)
                }

                VStack(alignment: .leading, spacing: 3) {
                    titleView
                    totalsView
                }
            }

            if let headline = rain.headline {
                Text(headline.text(store.timeLabels).nonBreakingWeatherUnits)
                    .font(.subheadline.weight(.medium))
                    .monospacedDigit()
                    .foregroundStyle(.primary)
                    .fixedSize(horizontal: false, vertical: true)
            }

            if !rain.isDry, let comparison = store.comparison {
                let trackFill = IOSTheme.subtleFill(scheme, contrast: contrast)
                let trackStroke = contrast == .increased ? IOSTheme.hairline(scheme, contrast: contrast) : Color.clear
                let tickGuideColor = scheme == .dark
                    ? Color.white.opacity(contrast == .increased ? 0.28 : 0.12)
                    : Color.black.opacity(contrast == .increased ? 0.24 : 0.09)
                let isRTL = layoutDirection == .rightToLeft
                VStack(spacing: stackRainRows ? 8 : 6) {
                    ForEach(rain.rows, id: \.modelID) { row in
                        if let model = WeatherModel.named(row.modelID) {
                            let modelDotColor = model.color(scheme)
                            let bar = Canvas { context, size in
                                guard size.width > 2, size.height > 2 else { return }
                                let trackRect = CGRect(origin: .zero, size: size)
                                let trackPath = Path(roundedRect: trackRect, cornerRadius: 3)
                                context.fill(trackPath, with: .color(trackFill))

                                let count = max(row.amounts.count, 1)
                                let slotW = size.width / CGFloat(count)
                                let barW = max(slotW - 1, 2)

                                // Subtle 6h / 12h / 18h vertical reference guides matching footer ticks
                                for tickHour in [6, 12, 18] where tickHour < count {
                                    let rawX = CGFloat(tickHour) * slotW
                                    let x = isRTL ? (size.width - rawX) : rawX
                                    var guide = Path()
                                    guide.move(to: CGPoint(x: x, y: 1))
                                    guide.addLine(to: CGPoint(x: x, y: size.height - 1))
                                    context.stroke(guide, with: .color(tickGuideColor), lineWidth: 0.75)
                                }

                                for idx in 0..<row.amounts.count {
                                    if let mm = row.amounts[idx], mm.isFinite, ConsensusEngine.isRain(mm) {
                                        let barColor = IOSTheme.rainIntensityColor(mm: mm, scheme: scheme)
                                        let rawX = CGFloat(idx) * slotW
                                        let barX = isRTL ? max(size.width - rawX - barW, 0) : rawX
                                        let rect = CGRect(x: barX, y: 0, width: barW, height: size.height)
                                        context.fill(
                                            Path(roundedRect: rect, cornerRadius: 2),
                                            with: .color(barColor)
                                        )
                                    }
                                }

                                if contrast == .increased {
                                    context.stroke(
                                        Path(roundedRect: trackRect.insetBy(dx: 0.5, dy: 0.5), cornerRadius: 3),
                                        with: .color(trackStroke),
                                        lineWidth: 0.75
                                    )
                                }
                            }
                            .environment(\.layoutDirection, .leftToRight)
                            .frame(height: 11)
                            .accessibilityHidden(true)

                            let dotSize = contrast == .increased
                                ? min(max(rawHCModelDotSize, 7.0), 14.5)
                                : min(max(rawModelDotSize, 6.0), 13.0)
                            let dotGap = min(max(rawModelDotGap, 5.0), 11.0)
                            let labelView = HStack(alignment: .center, spacing: dotGap) {
                                Circle()
                                    .fill(modelDotColor)
                                    .frame(width: dotSize, height: dotSize)
                                    .accessibilityHidden(true)
                                Text(model.shortName)
                                    .font(.caption.weight(.medium))
                                    .foregroundStyle(secondaryInk)
                                    .lineLimit(stackRainRows ? nil : 1)
                                    .minimumScaleFactor(stackRainRows ? 1.0 : 0.85)
                                    .fixedSize(horizontal: false, vertical: stackRainRows)
                            }
                            let rowA11y = rainModelAccessibilityLabel(model: model, row: row, grid: comparison.grid)

                            if stackRainRows {
                                VStack(alignment: .leading, spacing: 3) {
                                    labelView
                                    bar
                                }
                                .accessibilityElement(children: .ignore)
                                .accessibilityLabel(rowA11y)
                            } else {
                                HStack(spacing: 8) {
                                    labelView
                                        .frame(width: modelColW, alignment: .leading)
                                    bar
                                }
                                .accessibilityElement(children: .ignore)
                                .accessibilityLabel(rowA11y)
                            }
                        }
                    }

                    // Time tick footer aligned under bars (falls back cleanly to 3 ticks at extreme Dynamic Type)
                    HStack {
                        if !stackRainRows {
                            Spacer().frame(width: modelColW + 8)
                        }
                        ViewThatFits(in: .horizontal) {
                            HStack(spacing: 8) {
                                Text("Now").fixedSize(horizontal: true, vertical: false)
                                Spacer(minLength: 4)
                                if comparison.grid.size > 6 {
                                    Text(store.timeLabels.hour(comparison.grid.time(at: 6)))
                                        .fixedSize(horizontal: true, vertical: false)
                                    Spacer(minLength: 4)
                                }
                                if comparison.grid.size > 12 {
                                    Text(store.timeLabels.hour(comparison.grid.time(at: 12)))
                                        .fixedSize(horizontal: true, vertical: false)
                                    Spacer(minLength: 4)
                                }
                                if comparison.grid.size > 18 {
                                    Text(store.timeLabels.hour(comparison.grid.time(at: 18)))
                                        .fixedSize(horizontal: true, vertical: false)
                                    Spacer(minLength: 4)
                                }
                                Text("+24\u{00A0}h").fixedSize(horizontal: true, vertical: false)
                            }

                            HStack(spacing: 8) {
                                Text("Now").fixedSize(horizontal: true, vertical: false)
                                Spacer(minLength: 4)
                                if comparison.grid.size > 12 {
                                    Text(store.timeLabels.hour(comparison.grid.time(at: 12)))
                                        .fixedSize(horizontal: true, vertical: false)
                                    Spacer(minLength: 4)
                                }
                                Text("+24\u{00A0}h").fixedSize(horizontal: true, vertical: false)
                            }

                            HStack(spacing: 8) {
                                Text("Now").fixedSize(horizontal: true, vertical: false)
                                Spacer(minLength: 4)
                                Text("+24\u{00A0}h").fixedSize(horizontal: true, vertical: false)
                            }
                        }
                        .font(.caption2)
                        .monospacedDigit()
                        .foregroundStyle(secondaryInk)
                        .accessibilityHidden(true)
                    }
                    .padding(.top, 1)
                }
                .accessibilityElement(children: .contain)
                .accessibilityLabel(rainTimelineAccessibilityLabel(rain))
            }
        }
    }

    private func rainModelAccessibilityLabel(model: WeatherModel, row: RainTimeline.Row, grid: TimeGrid) -> String {
        let wetIndices = row.amounts.enumerated().compactMap { idx, mm -> Int? in
            guard let mm, mm.isFinite, ConsensusEngine.isRain(mm), idx < grid.size else { return nil }
            return idx
        }
        guard let first = wetIndices.first else {
            return "\(model.name), dry over the next 24 hours"
        }
        let peakMm = wetIndices.compactMap { row.amounts[$0] }.max() ?? 0
        let firstTime = first == 0 ? "now" : store.timeLabels.hour(grid.time(at: first))
        let countText = wetIndices.count == 1 ? "1 wet hour" : "\(wetIndices.count) wet hours"
        return "\(model.name), \(countText) starting \(firstTime), peak \(store.formatter.detailed(peakMm, metric: .rain))"
    }

    private func rainTimelineAccessibilityLabel(_ rain: RainTimeline) -> String {
        var parts = ["24-hour rain timeline"]
        if let headline = rain.headline {
            parts.append(headline.text(store.timeLabels))
        }
        if let totals = rain.totals24h, totals.medianTotalMm >= 0.05 {
            parts.append(precipTotalSummary(totals))
        }
        return parts.joined(separator: ". ")
    }

    private func precipTotalSummary(_ totals: PrecipitationTotals24h) -> String {
        if totals.hasSnow && totals.hasRain {
            return "\(store.formatter.precipitation(totals.rainMm)) rain · \(store.formatter.snowDepth(totals.estimatedSnowCm)) snow".nonBreakingWeatherUnits
        } else if totals.hasSnow {
            return "\(store.formatter.snowDepth(totals.estimatedSnowCm)) snow".nonBreakingWeatherUnits
        }
        return "\(store.formatter.precipitation(totals.medianTotalMm)) total".nonBreakingWeatherUnits
    }

    // MARK: - 7-Day Days Ahead

    private var daysAheadSection: some View {
        let weekMin = store.days.compactMap { $0.low?.min ?? $0.low?.median }.filter(\.isFinite).min() ?? 0
        let weekMax = store.days.compactMap { $0.high?.max ?? $0.high?.median }.filter(\.isFinite).max() ?? 30
        let span = max(weekMax - weekMin, 1)

        let secondaryInk = IOSTheme.secondaryInk(scheme, contrast: contrast)
        let accent = IOSTheme.accent(scheme, contrast: contrast)
        let headerTitle = Text("Days Ahead")
            .font(.footnote.weight(.semibold))
            .foregroundStyle(secondaryInk)
            .textCase(.uppercase)
            .tracking(0.5)
            .accessibilityAddTraits(.isHeader)

        let show48hButton = Group {
            if store.selectedDayIndex != nil {
                Button("Show 48\u{00A0}h") {
                    store.toggleDaySelection(at: store.selectedDayIndex ?? 0)
                }
                .font(.caption.weight(.semibold))
                .foregroundStyle(accent)
                .frame(minHeight: 44)
                .contentShape(Rectangle())
                .buttonStyle(.plain)
            }
        }

        return VStack(alignment: .leading, spacing: 6) {
            ViewThatFits(in: .horizontal) {
                HStack(spacing: 8) {
                    headerTitle
                        .fixedSize(horizontal: true, vertical: false)
                    Spacer(minLength: 8)
                    show48hButton
                        .fixedSize(horizontal: true, vertical: false)
                }

                VStack(alignment: .leading, spacing: 4) {
                    headerTitle
                    show48hButton
                }
            }
            .id("days-list")

            if let tomorrow = store.tomorrowDelta {
                Text(tomorrow.text(store.formatter))
                    .font(.subheadline.weight(.medium))
                    .monospacedDigit()
                    .foregroundStyle(.primary)
                    .fixedSize(horizontal: false, vertical: true)
            }

            VStack(spacing: 0) {
                ForEach(Array(store.days.enumerated()), id: \.offset) { index, day in
                    let isExpanded = store.expandedDayIndex == index
                    let isChartFocused = store.selectedDayIndex == index

                    VStack(alignment: .leading, spacing: 8) {
                        Button {
                            if reduceMotion {
                                store.expandedDayIndex = isExpanded ? nil : index
                            } else {
                                withAnimation(.easeOut(duration: 0.18)) {
                                    store.expandedDayIndex = isExpanded ? nil : index
                                }
                            }
                        } label: {
                            dayRowContent(
                                index: index,
                                day: day,
                                weekMin: weekMin,
                                weekMax: weekMax,
                                span: span,
                                isExpanded: isExpanded,
                                isChartFocused: isChartFocused
                            )
                            .padding(.vertical, 10)
                            .frame(minHeight: 46)
                            .contentShape(Rectangle())
                        }
                        .buttonStyle(.plain)
                        .accessibilityElement(children: .ignore)
                        .accessibilityLabel(dayAccessibilityLabel(index: index, day: day))
                        .accessibilityValue(isExpanded ? "Expanded" : "Collapsed")
                        .accessibilityHint(isExpanded ? "Double-tap to collapse daily breakdown." : "Double-tap to expand daily breakdown.")
                        .accessibilityAddTraits(isChartFocused ? .isSelected : [])

                        if isExpanded {
                            expandedDayDetail(day, index: index, isChartFocused: isChartFocused)
                                .padding(.bottom, 10)
                        }
                    }

                    if index < store.days.count - 1 {
                        HairlineDivider()
                    }
                }
            }
        }
    }

    @ViewBuilder
    private func dayRowContent(
        index: Int,
        day: DailyOutlook,
        weekMin: Double,
        weekMax: Double,
        span: Double,
        isExpanded: Bool,
        isChartFocused: Bool
    ) -> some View {
        let secondaryInk = IOSTheme.secondaryInk(scheme, contrast: contrast)
        let accent = IOSTheme.accent(scheme, contrast: contrast)
        let lowMedian = day.low?.median
        let highMedian = day.high?.median
        let lowText = lowMedian.flatMap { $0.isFinite ? store.formatter.temperature($0) : nil } ?? "—"
        let highText = highMedian.flatMap { $0.isFinite ? store.formatter.temperature($0) : nil } ?? "—"
        let rangeBar = GeometryReader { geo in
            let w = max(geo.size.width, 1)
            let safeLow = (lowMedian?.isFinite == true ? lowMedian! : weekMin)
            let safeHigh = (highMedian?.isFinite == true ? highMedian! : weekMax)
            let lowFrac = CGFloat(min(max((safeLow - weekMin) / span, 0), 1))
            let highFrac = CGFloat(min(max((safeHigh - weekMin) / span, 0), 1))
            let left = max(0, min(lowFrac, 0.92)) * w
            let desiredW = max(8, max(highFrac - lowFrac, 0.06) * w)
            let clampedW = max(6, min(desiredW, max(w - left, 6)))
            let lowStop = IOSTheme.temperatureGradientColor(safeLow, scheme: scheme)
            let midStop = IOSTheme.temperatureGradientColor((safeLow + safeHigh) / 2.0, scheme: scheme)
            let highStop = IOSTheme.temperatureGradientColor(safeHigh, scheme: scheme)
            ZStack(alignment: .leading) {
                Capsule()
                    .fill(IOSTheme.subtleFill(scheme, contrast: contrast))
                    .overlay(
                        Capsule()
                            .strokeBorder(contrast == .increased ? IOSTheme.hairline(scheme, contrast: contrast) : Color.clear, lineWidth: 0.75)
                    )
                    .frame(height: 5)
                Capsule()
                    .fill(
                        LinearGradient(
                            colors: [lowStop, midStop, highStop],
                            startPoint: .leading,
                            endPoint: .trailing
                        )
                    )
                    .frame(width: clampedW, height: 5)
                    .padding(.leading, left)
            }
            .frame(maxHeight: .infinity, alignment: .center)
        }
        .frame(minWidth: 36, idealHeight: 18, maxHeight: 18)

        let rainBadge = Group {
            if let rain = day.rain, rain.rainyModels > 0 {
                HStack(spacing: 3) {
                    Image(systemName: day.hasSnow ? "snowflake" : "drop.fill")
                        .font(.caption2)
                        .accessibilityHidden(true)
                    Text("\(rain.rainyModels)/\(rain.totalModels)")
                        .font(.caption.weight(.medium))
                        .monospacedDigit()
                        .lineLimit(1)
                }
                .fixedSize(horizontal: true, vertical: false)
                .foregroundStyle(day.hasSnow ? IOSTheme.snow(scheme) : IOSTheme.rain(scheme, contrast: contrast))
            } else {
                Text("Dry")
                    .font(.caption)
                    .lineLimit(1)
                    .fixedSize(horizontal: true, vertical: false)
                    .foregroundStyle(secondaryInk)
            }
        }

        if stackDayRows {
            let dayDotSize = contrast == .increased
                ? min(max(rawHCModelDotSize, 7.5), 14.0)
                : min(max(rawModelDotSize, 7.0), 13.0)
            let dayDotGap = min(max(rawModelDotGap, 8.0), 12.0)
            let dayTitleGroup = HStack(alignment: .center, spacing: dayDotGap) {
                Text(dayLabel(index: index, date: day.start))
                    .font(.subheadline.weight(isChartFocused ? .semibold : .medium))
                    .foregroundStyle(isChartFocused ? accent : .primary)
                    .fixedSize(horizontal: false, vertical: true)
                Circle()
                    .fill(day.confidence.map { IOSTheme.color(for: $0, scheme: scheme) } ?? secondaryInk.opacity(0.45))
                    .frame(width: dayDotSize, height: dayDotSize)
                    .accessibilityHidden(true)
            }
            let chevronIcon = Image(systemName: isExpanded ? "chevron.up" : "chevron.down")
                .font(.caption2.weight(.semibold))
                .foregroundStyle(secondaryInk)
                .accessibilityHidden(true)

            VStack(alignment: .leading, spacing: 6) {
                ViewThatFits(in: .horizontal) {
                    HStack(spacing: 8) {
                        dayTitleGroup
                            .fixedSize(horizontal: true, vertical: false)
                        Spacer(minLength: 6)
                        rainBadge
                        chevronIcon
                    }

                    VStack(alignment: .leading, spacing: 4) {
                        HStack(spacing: 8) {
                            dayTitleGroup
                            Spacer(minLength: 6)
                            chevronIcon
                        }
                        rainBadge
                    }
                }

                ViewThatFits(in: .horizontal) {
                    HStack(spacing: 10) {
                        Text(lowText)
                            .font(.subheadline)
                            .monospacedDigit()
                            .foregroundStyle(secondaryInk)
                            .fixedSize(horizontal: true, vertical: false)
                        rangeBar
                            .frame(minWidth: 52)
                        Text(highText)
                            .font(.subheadline.weight(.semibold))
                            .monospacedDigit()
                            .foregroundStyle(.primary)
                            .fixedSize(horizontal: true, vertical: false)
                    }

                    VStack(alignment: .leading, spacing: 6) {
                        HStack(spacing: 8) {
                            Text(lowText)
                                .font(.subheadline)
                                .monospacedDigit()
                                .foregroundStyle(secondaryInk)
                                .fixedSize(horizontal: true, vertical: false)
                            Spacer(minLength: 8)
                            Text(highText)
                                .font(.subheadline.weight(.semibold))
                                .monospacedDigit()
                                .foregroundStyle(.primary)
                                .fixedSize(horizontal: true, vertical: false)
                        }
                        rangeBar
                    }
                }
            }
        } else {
            let tempW = min(max(scaledTempWidth, 40), 58)
            let dayW = min(scaledDayLabelWidth, 94)
            let rainColW = min(max(scaledRainBadgeWidth, 46), 60)
            HStack(spacing: 7) {
                Text(dayLabel(index: index, date: day.start))
                    .font(.subheadline.weight(isChartFocused ? .semibold : .medium))
                    .foregroundStyle(isChartFocused ? accent : .primary)
                    .lineLimit(1)
                    .minimumScaleFactor(0.85)
                    .frame(width: dayW, alignment: .leading)

                Circle()
                    .fill(day.confidence.map { IOSTheme.color(for: $0, scheme: scheme) } ?? secondaryInk.opacity(0.45))
                    .frame(width: 6, height: 6)
                    .accessibilityHidden(true)

                rainBadge
                    .frame(width: rainColW, alignment: .leading)

                Text(lowText)
                    .font(.subheadline)
                    .monospacedDigit()
                    .foregroundStyle(secondaryInk)
                    .lineLimit(1)
                    .minimumScaleFactor(0.85)
                    .frame(width: tempW, alignment: .trailing)

                rangeBar

                Text(highText)
                    .font(.subheadline.weight(.semibold))
                    .monospacedDigit()
                    .foregroundStyle(.primary)
                    .lineLimit(1)
                    .minimumScaleFactor(0.85)
                    .frame(width: tempW, alignment: .trailing)

                Image(systemName: isExpanded ? "chevron.up" : "chevron.down")
                    .font(.caption2.weight(.semibold))
                    .foregroundStyle(secondaryInk)
                    .accessibilityHidden(true)
            }
        }
    }

    private func dayAccessibilityLabel(index: Int, day: DailyOutlook) -> String {
        var parts = [dayLabel(index: index, date: day.start)]
        if let hi = day.high {
            parts.append("high \(store.formatter.temperature(hi.median))")
        }
        if let lo = day.low {
            parts.append("low \(store.formatter.temperature(lo.median))")
        }
        if let conf = day.confidence {
            parts.append("\(conf.label) agreement")
        }
        if let rain = day.rain, rain.rainyModels > 0 {
            let precipType = day.hasSnow ? "snow" : "rain"
            parts.append("\(rain.rainyModels) of \(rain.totalModels) models see \(precipType)")
        } else {
            parts.append("dry")
        }
        return parts.joined(separator: ", ")
    }

    private func expandedDayDetail(_ day: DailyOutlook, index: Int, isChartFocused: Bool) -> some View {
        let secondaryInk = IOSTheme.secondaryInk(scheme, contrast: contrast)
        let accent = IOSTheme.accent(scheme, contrast: contrast)
        let inspectButton = Button {
            store.toggleDaySelection(at: index)
        } label: {
            Text(isChartFocused ? "Unfocus chart" : "Inspect in chart")
                .font(.caption.weight(.semibold))
                .foregroundStyle(accent)
                .frame(minHeight: 44)
                .contentShape(Rectangle())
        }
        .buttonStyle(.plain)

        var metaParts: [String] = []
        if let precip = day.precipitation, precip >= 0.05 {
            metaParts.append("Precip ~\(store.formatter.precipitation(precip))".nonBreakingWeatherUnits)
        }
        if let high = day.high, high.spread >= 1 {
            metaParts.append("High spread ±\(store.formatter.delta(high.spread / 2, metric: .temperature))".nonBreakingWeatherUnits)
        }
        let metaLine = metaParts.joined(separator: " · ")

        let singleColumnModels = dynamicTypeSize.isAccessibilitySize || (containerWidth > 0 && containerWidth < 310)
        let modelGridColumns = Array(
            repeating: GridItem(.flexible(minimum: 110), spacing: 18, alignment: .leading),
            count: singleColumnModels ? 1 : 2
        )

        return VStack(alignment: .leading, spacing: 10) {
            if day.sparkline.count >= 2 {
                daySparklineCanvas(day.sparkline)
                    .frame(height: 54)
                    .accessibilityHidden(true)
            }

            if dynamicTypeSize.isAccessibilitySize {
                VStack(alignment: .leading, spacing: 4) {
                    if !metaLine.isEmpty {
                        Text(metaLine)
                            .font(.caption)
                            .foregroundStyle(secondaryInk)
                            .monospacedDigit()
                            .fixedSize(horizontal: false, vertical: true)
                    }
                    inspectButton
                }
            } else {
                ViewThatFits(in: .horizontal) {
                    HStack(alignment: .center, spacing: 8) {
                        if !metaLine.isEmpty {
                            Text(metaLine)
                                .font(.caption)
                                .foregroundStyle(secondaryInk)
                                .monospacedDigit()
                                .fixedSize(horizontal: true, vertical: false)
                        }
                        Spacer(minLength: 8)
                        inspectButton
                            .fixedSize(horizontal: true, vertical: false)
                    }

                    VStack(alignment: .leading, spacing: 2) {
                        if !metaLine.isEmpty {
                            Text(metaLine)
                                .font(.caption)
                                .foregroundStyle(secondaryInk)
                                .monospacedDigit()
                                .fixedSize(horizontal: false, vertical: true)
                        }
                        inspectButton
                    }
                }
            }

            if !day.modelSummaries.isEmpty {
                let summaryDotSize = contrast == .increased
                    ? min(max(rawHCModelDotSize, 7.0), 14.0)
                    : min(max(rawModelDotSize, 6.0), 13.0)
                let summaryDotGap = min(max(rawModelDotGap, 6.0), 11.0)
                HairlineDivider()
                LazyVGrid(columns: modelGridColumns, alignment: .leading, spacing: 6) {
                    ForEach(day.modelSummaries, id: \.modelID) { item in
                        if let model = WeatherModel.named(item.modelID) {
                            HStack(alignment: .center, spacing: summaryDotGap) {
                                Circle()
                                    .fill(model.color(scheme))
                                    .frame(width: summaryDotSize, height: summaryDotSize)
                                    .accessibilityHidden(true)
                                Text(model.shortName)
                                    .font(.caption.weight(.medium))
                                    .foregroundStyle(secondaryInk)
                                    .lineLimit(1)
                                    .minimumScaleFactor(0.85)
                                Spacer(minLength: 6)
                                if let lo = item.lowTempC, let hi = item.highTempC {
                                    Text("\(store.formatter.temperature(lo)) / \(store.formatter.temperature(hi))")
                                        .font(.caption.weight(.semibold))
                                        .monospacedDigit()
                                        .foregroundStyle(.primary)
                                        .lineLimit(1)
                                        .fixedSize(horizontal: true, vertical: false)
                                }
                            }
                            .accessibilityElement(children: .combine)
                        }
                    }
                }
            }
        }
        .padding(.horizontal, 12)
        .padding(.vertical, 10)
        .background(
            RoundedRectangle(cornerRadius: 10, style: .continuous)
                .fill(IOSTheme.elevated(scheme, contrast: contrast))
        )
        .overlay(
            RoundedRectangle(cornerRadius: 10, style: .continuous)
                .strokeBorder(
                    contrast == .increased
                        ? IOSTheme.controlBorder(scheme, contrast: contrast)
                        : IOSTheme.hairline(scheme, contrast: contrast),
                    lineWidth: IOSTheme.hairlineWidth(contrast)
                )
        )
    }

    private func daySparklineCanvas(_ points: [DailySparklinePoint]) -> some View {
        let temps = points.flatMap { [$0.tempMin, $0.tempMax, $0.tempMedian].compactMap { $0 }.filter(\.isFinite) }
        let lo = (temps.min() ?? 0) - 1
        let hi = (temps.max() ?? 20) + 1
        let span = max(hi - lo, 1)
        let rainColor = IOSTheme.rain(scheme, contrast: contrast)
        let bandColor = (scheme == .dark ? Color.white : Color.black).opacity(contrast == .increased ? 0.18 : 0.10)
        let lineColor: Color = scheme == .dark ? .white : .black

        return Canvas { context, size in
            guard size.width > 4, size.height > 12, !points.isEmpty else { return }
            let n = max(points.count - 1, 1)
            let minY: CGFloat = 6
            let maxY: CGFloat = size.height - 6
            func px(_ i: Int) -> CGFloat {
                points.count == 1 ? size.width / 2 : CGFloat(i) / CGFloat(n) * size.width
            }
            func py(_ temp: Double) -> CGFloat {
                let norm = min(max((temp - lo) / span, 0), 1)
                return maxY - CGFloat(norm) * (maxY - minY)
            }

            // Rain bars
            for (i, pt) in points.enumerated() where pt.precipMedianMm.isFinite && pt.precipMedianMm >= 0.1 {
                let h = min(max(CGFloat(pt.precipMedianMm / 4.0) * 18, 2), min(18, size.height - 4))
                let rect = CGRect(x: px(i) - 2, y: size.height - h, width: 4, height: h)
                context.fill(Path(roundedRect: rect, cornerRadius: 1), with: .color(rainColor.opacity(0.45)))
            }

            // Segmented smooth monotone spread ribbon (breaks across missing interior hours)
            var upperRun: [SplinePoint] = []
            var lowerRun: [SplinePoint] = []
            func flushBand() {
                defer {
                    upperRun.removeAll(keepingCapacity: true)
                    lowerRun.removeAll(keepingCapacity: true)
                }
                guard !upperRun.isEmpty else { return }
                if upperRun.count == 1 {
                    let top = upperRun[0]
                    let bot = lowerRun[0]
                    let h = abs(bot.y - top.y)
                    if h >= 1 {
                        context.fill(
                            Path(roundedRect: CGRect(x: top.x - 2, y: min(top.y, bot.y), width: 4, height: max(h, 2)), cornerRadius: 2),
                            with: .color(bandColor)
                        )
                    }
                    return
                }
                let upperSegs = MonotoneSpline.segments(for: upperRun)
                let lowerSegs = MonotoneSpline.reversed(MonotoneSpline.segments(for: lowerRun))
                var band = Path()
                band.move(to: CGPoint(x: upperRun[0].x, y: upperRun[0].y))
                for s in upperSegs {
                    band.addCurve(
                        to: CGPoint(x: s.end.x, y: min(max(s.end.y, minY), maxY)),
                        control1: CGPoint(x: s.control1.x, y: min(max(s.control1.y, minY), maxY)),
                        control2: CGPoint(x: s.control2.x, y: min(max(s.control2.y, minY), maxY))
                    )
                }
                if let lastLow = lowerRun.last {
                    band.addLine(to: CGPoint(x: lastLow.x, y: lastLow.y))
                }
                for s in lowerSegs {
                    band.addCurve(
                        to: CGPoint(x: s.end.x, y: min(max(s.end.y, minY), maxY)),
                        control1: CGPoint(x: s.control1.x, y: min(max(s.control1.y, minY), maxY)),
                        control2: CGPoint(x: s.control2.x, y: min(max(s.control2.y, minY), maxY))
                    )
                }
                band.closeSubpath()
                context.fill(band, with: .color(bandColor))
            }

            for (i, pt) in points.enumerated() {
                if let mx = pt.tempMax, let mn = pt.tempMin, mx.isFinite, mn.isFinite {
                    upperRun.append(SplinePoint(x: Double(px(i)), y: Double(py(mx))))
                    lowerRun.append(SplinePoint(x: Double(px(i)), y: Double(py(mn))))
                } else {
                    flushBand()
                }
            }
            flushBand()

            // Segmented smooth monotone median curve
            var medianRun: [SplinePoint] = []
            func flushMedian() {
                defer { medianRun.removeAll(keepingCapacity: true) }
                guard !medianRun.isEmpty else { return }
                if medianRun.count == 1, let pt = medianRun.first {
                    context.fill(
                        Path(ellipseIn: CGRect(x: pt.x - 2.5, y: pt.y - 2.5, width: 5, height: 5)),
                        with: .color(lineColor)
                    )
                    return
                }
                let segs = MonotoneSpline.segments(for: medianRun)
                var line = Path()
                line.move(to: CGPoint(x: medianRun[0].x, y: medianRun[0].y))
                for s in segs {
                    line.addCurve(
                        to: CGPoint(x: s.end.x, y: min(max(s.end.y, minY), maxY)),
                        control1: CGPoint(x: s.control1.x, y: min(max(s.control1.y, minY), maxY)),
                        control2: CGPoint(x: s.control2.x, y: min(max(s.control2.y, minY), maxY))
                    )
                }
                context.stroke(line, with: .color(lineColor), style: StrokeStyle(lineWidth: 2, lineCap: .round, lineJoin: .round))
            }

            for (i, pt) in points.enumerated() {
                if let med = pt.tempMedian, med.isFinite {
                    medianRun.append(SplinePoint(x: Double(px(i)), y: Double(py(med))))
                } else {
                    flushMedian()
                }
            }
            flushMedian()
        }
        .environment(\.layoutDirection, .leftToRight)
    }

    private func dayLabel(index: Int, date: Date) -> String {
        if index == 0 { return "Today" }
        if index == 1 { return "Tomorrow" }
        return store.timeLabels.weekday(date)
    }
}
