// SPDX-License-Identifier: LGPL-3.0-only
import SwiftUI

/// 24-hour Rain Timeline + 7-Day Days Ahead outlook with inline expandable multi-model sparklines.
struct DaysAheadAndRainView: View {
    @ObservedObject var store: IOSWeatherStore

    @Environment(\.colorScheme) private var scheme
    @Environment(\.effectiveContrast) private var contrast
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize
    @ScaledMetric(relativeTo: .footnote) private var scaledDayLabelWidth: CGFloat = 76
    @ScaledMetric(relativeTo: .footnote) private var scaledTempWidth: CGFloat = 46
    @ScaledMetric(relativeTo: .caption) private var scaledRainLabelWidth: CGFloat = 82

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
        let titleView = Text("Next 24 Hours · Rain")
            .font(.footnote.weight(.semibold))
            .foregroundStyle(.secondary)
            .textCase(.uppercase)
            .tracking(0.5)
            .accessibilityAddTraits(.isHeader)

        let totalsView = Group {
            if let totals = rain.totals24h, totals.medianTotalMm >= 0.05 {
                Text(precipTotalSummary(totals))
                    .font(.caption.weight(.medium))
                    .monospacedDigit()
                    .foregroundStyle(IOSTheme.rain(scheme))
                    .lineLimit(dynamicTypeSize.isAccessibilitySize ? nil : 1)
                    .fixedSize(horizontal: false, vertical: true)
            }
        }

        return VStack(alignment: .leading, spacing: 10) {
            ViewThatFits(in: .horizontal) {
                HStack(alignment: .center, spacing: 8) {
                    titleView
                        .fixedSize(horizontal: true, vertical: false)
                    Spacer(minLength: 8)
                    totalsView
                        .fixedSize(horizontal: true, vertical: false)
                }
                .frame(minHeight: 36)

                VStack(alignment: .leading, spacing: 4) {
                    titleView
                    totalsView
                }
            }

            if let headline = rain.headline {
                Text(headline.text(store.timeLabels))
                    .font(.subheadline.weight(.medium))
                    .foregroundStyle(.primary)
                    .fixedSize(horizontal: false, vertical: true)
            }

            if !rain.isDry, let comparison = store.comparison {
                let trackFill = IOSTheme.subtleFill(scheme, contrast: contrast)
                VStack(spacing: 6) {
                    ForEach(rain.rows, id: \.modelID) { row in
                        if let model = WeatherModel.named(row.modelID) {
                            let modelDotColor = model.color(scheme)
                            let bar = Canvas { context, size in
                                guard size.width > 2, size.height > 2 else { return }
                                context.fill(
                                    Path(roundedRect: CGRect(origin: .zero, size: size), cornerRadius: 3),
                                    with: .color(trackFill)
                                )
                                let count = max(row.amounts.count, 1)
                                let slotW = size.width / CGFloat(count)
                                let barW = max(slotW - 1, 2)
                                for idx in 0..<row.amounts.count {
                                    if let mm = row.amounts[idx], mm.isFinite, ConsensusEngine.isRain(mm) {
                                        let barColor = IOSTheme.rainIntensityColor(mm: mm, scheme: scheme)
                                        let rect = CGRect(x: CGFloat(idx) * slotW, y: 0, width: barW, height: size.height)
                                        context.fill(
                                            Path(roundedRect: rect, cornerRadius: 2),
                                            with: .color(barColor)
                                        )
                                    }
                                }
                            }
                            .environment(\.layoutDirection, .leftToRight)
                            .frame(height: 11)
                            .accessibilityHidden(true)

                            let labelView = HStack(spacing: 5) {
                                Circle()
                                    .fill(modelDotColor)
                                    .frame(width: 6, height: 6)
                                    .accessibilityHidden(true)
                                Text(model.shortName)
                                    .font(.caption.weight(.medium))
                                    .foregroundStyle(.secondary)
                                    .lineLimit(1)
                                    .minimumScaleFactor(0.85)
                            }

                            if stackRainRows {
                                VStack(alignment: .leading, spacing: 3) {
                                    labelView
                                    bar
                                }
                            } else {
                                HStack(spacing: 8) {
                                    labelView
                                        .frame(width: modelColW, alignment: .leading)
                                    bar
                                }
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
                                Text("+24h").fixedSize(horizontal: true, vertical: false)
                            }

                            HStack(spacing: 8) {
                                Text("Now").fixedSize(horizontal: true, vertical: false)
                                Spacer(minLength: 4)
                                if comparison.grid.size > 12 {
                                    Text(store.timeLabels.hour(comparison.grid.time(at: 12)))
                                        .fixedSize(horizontal: true, vertical: false)
                                    Spacer(minLength: 4)
                                }
                                Text("+24h").fixedSize(horizontal: true, vertical: false)
                            }

                            HStack(spacing: 8) {
                                Text("Now").fixedSize(horizontal: true, vertical: false)
                                Spacer(minLength: 4)
                                Text("+24h").fixedSize(horizontal: true, vertical: false)
                            }
                        }
                        .font(.caption2)
                        .monospacedDigit()
                        .foregroundStyle(.secondary)
                        .accessibilityHidden(true)
                    }
                }
                .accessibilityElement(children: .ignore)
                .accessibilityLabel(rainTimelineAccessibilityLabel(rain))
            }
        }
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
            return "\(store.formatter.precipitation(totals.rainMm)) rain · \(store.formatter.snowDepth(totals.estimatedSnowCm)) snow"
        } else if totals.hasSnow {
            return "\(store.formatter.snowDepth(totals.estimatedSnowCm)) snow"
        }
        return "\(store.formatter.precipitation(totals.medianTotalMm)) total"
    }

    // MARK: - 7-Day Days Ahead

    private var daysAheadSection: some View {
        let weekMin = store.days.compactMap { $0.low?.min ?? $0.low?.median }.filter(\.isFinite).min() ?? 0
        let weekMax = store.days.compactMap { $0.high?.max ?? $0.high?.median }.filter(\.isFinite).max() ?? 30
        let span = max(weekMax - weekMin, 1)

        let headerTitle = Text("Days Ahead")
            .font(.footnote.weight(.semibold))
            .foregroundStyle(.secondary)
            .textCase(.uppercase)
            .tracking(0.5)
            .accessibilityAddTraits(.isHeader)

        let show48hButton = Group {
            if store.selectedDayIndex != nil {
                Button("Show 48h") {
                    store.toggleDaySelection(at: store.selectedDayIndex ?? 0)
                }
                .font(.caption.weight(.semibold))
                .foregroundStyle(IOSTheme.accent(scheme))
                .frame(minHeight: 44)
                .contentShape(Rectangle())
                .buttonStyle(.plain)
            }
        }

        return VStack(alignment: .leading, spacing: 10) {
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

            VStack(spacing: 0) {
                ForEach(Array(store.days.enumerated()), id: \.offset) { index, day in
                    let isExpanded = store.expandedDayIndex == index
                    let isChartFocused = store.selectedDayIndex == index

                    VStack(alignment: .leading, spacing: 8) {
                        Button {
                            withAnimation(.easeOut(duration: 0.18)) {
                                store.expandedDayIndex = isExpanded ? nil : index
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
                        .accessibilityHint(isExpanded ? "Double-tap to collapse daily breakdown." : "Double-tap to expand daily breakdown.")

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
                    .offset(x: left)
            }
            .frame(maxHeight: .infinity, alignment: .center)
        }
        .frame(minWidth: 36, idealHeight: 18, maxHeight: 18)

        let rainBadge = Group {
            if let rain = day.rain, rain.rainyModels > 0 {
                HStack(spacing: 3) {
                    Image(systemName: day.hasSnow ? "snowflake" : "drop.fill")
                        .font(.caption2)
                    Text("\(rain.rainyModels)/\(rain.totalModels)")
                        .font(.caption.weight(.medium))
                        .monospacedDigit()
                        .lineLimit(1)
                }
                .fixedSize(horizontal: true, vertical: false)
                .foregroundStyle(day.hasSnow ? IOSTheme.snow(scheme) : IOSTheme.rain(scheme))
            } else {
                Text("Dry")
                    .font(.caption)
                    .lineLimit(1)
                    .fixedSize(horizontal: true, vertical: false)
                    .foregroundStyle(.secondary)
            }
        }

        if stackDayRows {
            let dayTitleGroup = HStack(spacing: 8) {
                Text(dayLabel(index: index, date: day.start))
                    .font(.subheadline.weight(isChartFocused ? .semibold : .medium))
                    .foregroundStyle(isChartFocused ? IOSTheme.accent(scheme) : .primary)
                    .fixedSize(horizontal: false, vertical: true)
                Circle()
                    .fill(day.confidence.map { IOSTheme.color(for: $0, scheme: scheme) } ?? Color.secondary.opacity(0.4))
                    .frame(width: 7, height: 7)
            }
            let chevronIcon = Image(systemName: isExpanded ? "chevron.up" : "chevron.down")
                .font(.caption2.weight(.semibold))
                .foregroundStyle(.secondary)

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
                            .foregroundStyle(.secondary)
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
                                .foregroundStyle(.secondary)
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
            let tempW = min(scaledTempWidth, 64)
            let dayW = min(scaledDayLabelWidth, 98)
            HStack(spacing: 8) {
                Text(dayLabel(index: index, date: day.start))
                    .font(.subheadline.weight(isChartFocused ? .semibold : .medium))
                    .foregroundStyle(isChartFocused ? IOSTheme.accent(scheme) : .primary)
                    .lineLimit(1)
                    .minimumScaleFactor(0.85)
                    .frame(width: dayW, alignment: .leading)

                Circle()
                    .fill(day.confidence.map { IOSTheme.color(for: $0, scheme: scheme) } ?? Color.secondary.opacity(0.4))
                    .frame(width: 6, height: 6)

                rainBadge
                    .frame(minWidth: 46, alignment: .leading)

                Text(lowText)
                    .font(.subheadline)
                    .monospacedDigit()
                    .foregroundStyle(.secondary)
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
                    .foregroundStyle(.secondary)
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
        let inspectButton = Button {
            store.toggleDaySelection(at: index)
        } label: {
            Text(isChartFocused ? "Unfocus chart" : "Inspect in chart")
                .font(.caption.weight(.semibold))
                .foregroundStyle(IOSTheme.accent(scheme))
                .frame(minHeight: 44)
                .contentShape(Rectangle())
        }
        .buttonStyle(.plain)

        return VStack(alignment: .leading, spacing: 10) {
            if day.sparkline.count >= 2 {
                daySparklineCanvas(day.sparkline)
                    .frame(height: 56)
                    .accessibilityHidden(true)
            }

            if dynamicTypeSize.isAccessibilitySize {
                VStack(alignment: .leading, spacing: 6) {
                    if let precip = day.precipitation, precip >= 0.05 {
                        Text("Precip ~\(store.formatter.precipitation(precip))")
                            .font(.caption)
                            .foregroundStyle(.secondary)
                            .monospacedDigit()
                    }
                    if let high = day.high, high.spread >= 1 {
                        Text("High spread ±\(store.formatter.delta(high.spread / 2, metric: .temperature))")
                            .font(.caption)
                            .foregroundStyle(.secondary)
                            .monospacedDigit()
                    }
                    inspectButton
                }
            } else {
                HStack {
                    if let precip = day.precipitation, precip >= 0.05 {
                        Text("Precip ~\(store.formatter.precipitation(precip))")
                            .font(.caption)
                            .foregroundStyle(.secondary)
                            .monospacedDigit()
                    }
                    if let high = day.high, high.spread >= 1 {
                        Text("High spread ±\(store.formatter.delta(high.spread / 2, metric: .temperature))")
                            .font(.caption)
                            .foregroundStyle(.secondary)
                            .monospacedDigit()
                    }
                    Spacer()
                    inspectButton
                }
            }

            if !day.modelSummaries.isEmpty {
                ScrollView(.horizontal, showsIndicators: false) {
                    HStack(spacing: 8) {
                        ForEach(day.modelSummaries, id: \.modelID) { item in
                            if let model = WeatherModel.named(item.modelID) {
                                HStack(spacing: 4) {
                                    Circle()
                                        .fill(model.color(scheme))
                                        .frame(width: 6, height: 6)
                                        .accessibilityHidden(true)
                                    Text(model.shortName)
                                        .font(.caption2.weight(.medium))
                                        .foregroundStyle(.secondary)
                                        .fixedSize(horizontal: true, vertical: false)
                                    if let lo = item.lowTempC, let hi = item.highTempC {
                                        Text("\(store.formatter.temperature(lo))/\(store.formatter.temperature(hi))")
                                            .font(.caption2.weight(.semibold))
                                            .monospacedDigit()
                                            .fixedSize(horizontal: true, vertical: false)
                                    }
                                }
                                .padding(.horizontal, 8)
                                .padding(.vertical, 4)
                                .background(
                                    Capsule().fill(IOSTheme.subtleFill(scheme, contrast: contrast))
                                )
                                .overlay(
                                    Capsule().strokeBorder(IOSTheme.controlBorder(scheme, contrast: contrast), lineWidth: 1)
                                )
                                .accessibilityElement(children: .combine)
                            }
                        }
                    }
                }
            }
        }
        .padding(12)
        .background(
            RoundedRectangle(cornerRadius: 10, style: .continuous)
                .fill(IOSTheme.elevated(scheme, contrast: contrast))
        )
        .overlay(
            RoundedRectangle(cornerRadius: 10, style: .continuous)
                .strokeBorder(IOSTheme.controlBorder(scheme, contrast: contrast), lineWidth: 1)
        )
    }

    private func daySparklineCanvas(_ points: [DailySparklinePoint]) -> some View {
        let temps = points.flatMap { [$0.tempMin, $0.tempMax, $0.tempMedian].compactMap { $0 }.filter(\.isFinite) }
        let lo = (temps.min() ?? 0) - 1
        let hi = (temps.max() ?? 20) + 1
        let span = max(hi - lo, 1)
        let rainColor = IOSTheme.rain(scheme)
        let bandColor = (scheme == .dark ? Color.white : Color.black).opacity(contrast == .increased ? 0.16 : 0.10)
        let lineColor: Color = scheme == .dark ? .white : .black

        return Canvas { context, size in
            guard size.width > 4, size.height > 12, !points.isEmpty else { return }
            let n = max(points.count - 1, 1)
            func px(_ i: Int) -> CGFloat {
                points.count == 1 ? size.width / 2 : CGFloat(i) / CGFloat(n) * size.width
            }
            func py(_ temp: Double) -> CGFloat {
                let norm = min(max((temp - lo) / span, 0), 1)
                return size.height - 6 - CGFloat(norm) * (size.height - 12)
            }

            // Rain bars
            for (i, pt) in points.enumerated() where pt.precipMedianMm.isFinite && pt.precipMedianMm >= 0.1 {
                let h = min(max(CGFloat(pt.precipMedianMm / 4.0) * 18, 2), min(18, size.height - 4))
                let rect = CGRect(x: px(i) - 2, y: size.height - h, width: 4, height: h)
                context.fill(Path(roundedRect: rect, cornerRadius: 1), with: .color(rainColor.opacity(0.45)))
            }

            // Segmented spread ribbon (breaks across missing interior hours)
            var upperRun: [CGPoint] = []
            var lowerRun: [CGPoint] = []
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
                var band = Path()
                band.move(to: upperRun[0])
                for p in upperRun.dropFirst() { band.addLine(to: p) }
                for p in lowerRun.reversed() { band.addLine(to: p) }
                band.closeSubpath()
                context.fill(band, with: .color(bandColor))
            }

            for (i, pt) in points.enumerated() {
                if let mx = pt.tempMax, let mn = pt.tempMin, mx.isFinite, mn.isFinite {
                    upperRun.append(CGPoint(x: px(i), y: py(mx)))
                    lowerRun.append(CGPoint(x: px(i), y: py(mn)))
                } else {
                    flushBand()
                }
            }
            flushBand()

            // Segmented median line (breaks across missing interior hours, renders dot for 1-point runs)
            var medianRun: [CGPoint] = []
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
                var line = Path()
                line.move(to: medianRun[0])
                for p in medianRun.dropFirst() { line.addLine(to: p) }
                context.stroke(line, with: .color(lineColor), style: StrokeStyle(lineWidth: 2, lineCap: .round, lineJoin: .round))
            }

            for (i, pt) in points.enumerated() {
                if let med = pt.tempMedian, med.isFinite {
                    medianRun.append(CGPoint(x: px(i), y: py(med)))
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
