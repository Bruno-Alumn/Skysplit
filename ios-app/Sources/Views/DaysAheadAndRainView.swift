// SPDX-License-Identifier: LGPL-3.0-only
import SwiftUI

/// 24-hour Rain Timeline + 7-Day Days Ahead outlook with inline expandable multi-model sparklines.
struct DaysAheadAndRainView: View {
    @ObservedObject var store: IOSWeatherStore

    @Environment(\.colorScheme) private var scheme
    @Environment(\.colorSchemeContrast) private var contrast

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
    }

    // MARK: - 24h Rain Timeline

    private func rainTimelineSection(_ rain: RainTimeline) -> some View {
        VStack(alignment: .leading, spacing: 10) {
            HStack(alignment: .firstTextBaseline) {
                Text("Next 24 Hours · Rain")
                    .font(.system(size: 13, weight: .semibold))
                    .foregroundStyle(.secondary)
                    .textCase(.uppercase)
                    .tracking(0.5)
                    .accessibilityAddTraits(.isHeader)
                Spacer()
                if let totals = rain.totals24h, totals.medianTotalMm >= 0.05 {
                    Text(precipTotalSummary(totals))
                        .font(.system(size: 12, weight: .medium))
                        .monospacedDigit()
                        .foregroundStyle(IOSTheme.rain(scheme))
                }
            }

            if let headline = rain.headline {
                Text(headline.text(store.timeLabels))
                    .font(.system(size: 14, weight: .medium))
                    .foregroundStyle(.primary)
            }

            if !rain.isDry, let comparison = store.comparison {
                VStack(spacing: 6) {
                    ForEach(rain.rows, id: \.modelID) { row in
                        if let model = WeatherModel.named(row.modelID) {
                            HStack(spacing: 8) {
                                Text(model.shortName)
                                    .font(.system(size: 11.5, weight: .medium))
                                    .foregroundStyle(.secondary)
                                    .frame(width: 68, alignment: .leading)
                                    .lineLimit(1)

                                GeometryReader { geo in
                                    let count = max(row.amounts.count, 1)
                                    let slotW = geo.size.width / CGFloat(count)
                                    ZStack(alignment: .leading) {
                                        RoundedRectangle(cornerRadius: 3, style: .continuous)
                                            .fill(IOSTheme.subtleFill(scheme))
                                        ForEach(0..<count, id: \.self) { idx in
                                            if let mm = row.amounts[idx], ConsensusEngine.isRain(mm) {
                                                let intensity = min(max((mm / 4.0).squareRoot(), 0.25), 1.0)
                                                RoundedRectangle(cornerRadius: 2, style: .continuous)
                                                    .fill(model.color(scheme).opacity(0.35 + 0.65 * intensity))
                                                    .frame(width: max(slotW - 1, 2))
                                                    .offset(x: CGFloat(idx) * slotW)
                                            }
                                        }
                                    }
                                }
                                .frame(height: 11)
                            }
                        }
                    }

                    // Time tick footer aligned under bars
                    HStack {
                        Spacer().frame(width: 76)
                        HStack {
                            Text("Now")
                            Spacer()
                            if comparison.grid.size > 6 {
                                Text(store.timeLabels.hour(comparison.grid.time(at: 6)))
                                Spacer()
                            }
                            if comparison.grid.size > 12 {
                                Text(store.timeLabels.hour(comparison.grid.time(at: 12)))
                                Spacer()
                            }
                            if comparison.grid.size > 18 {
                                Text(store.timeLabels.hour(comparison.grid.time(at: 18)))
                                Spacer()
                            }
                            Text("+24h")
                        }
                        .font(.system(size: 10))
                        .monospacedDigit()
                        .foregroundStyle(.secondary)
                    }
                }
            }
        }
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
        let weekMin = store.days.compactMap { $0.low?.min ?? $0.low?.median }.min() ?? 0
        let weekMax = store.days.compactMap { $0.high?.max ?? $0.high?.median }.max() ?? 30
        let span = max(weekMax - weekMin, 1)

        return VStack(alignment: .leading, spacing: 10) {
            HStack {
                Text("Days Ahead")
                    .font(.system(size: 13, weight: .semibold))
                    .foregroundStyle(.secondary)
                    .textCase(.uppercase)
                    .tracking(0.5)
                    .accessibilityAddTraits(.isHeader)
                Spacer()
                if store.selectedDayIndex != nil {
                    Button("Show 48h") {
                        store.toggleDaySelection(at: store.selectedDayIndex ?? 0)
                    }
                    .font(.system(size: 12, weight: .medium))
                    .foregroundStyle(IOSTheme.accent(scheme))
                    .buttonStyle(.plain)
                }
            }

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
                            HStack(spacing: 10) {
                                Text(dayLabel(index: index, date: day.start))
                                    .font(.system(size: 14, weight: isChartFocused ? .semibold : .medium))
                                    .foregroundStyle(isChartFocused ? IOSTheme.accent(scheme) : .primary)
                                    .frame(width: 68, alignment: .leading)

                                // Confidence indicator dot
                                Circle()
                                    .fill(day.confidence.map { IOSTheme.color(for: $0, scheme: scheme) } ?? Color.secondary.opacity(0.4))
                                    .frame(width: 6, height: 6)

                                // Rain summary
                                Group {
                                    if let rain = day.rain, rain.rainyModels > 0 {
                                        HStack(spacing: 3) {
                                            Image(systemName: day.hasSnow ? "snowflake" : "drop.fill")
                                                .font(.system(size: 10))
                                            Text("\(rain.rainyModels)/\(rain.totalModels)")
                                                .font(.system(size: 11.5, weight: .medium))
                                                .monospacedDigit()
                                        }
                                        .foregroundStyle(day.hasSnow ? IOSTheme.snow(scheme) : IOSTheme.rain(scheme))
                                    } else {
                                        Text("Dry")
                                            .font(.system(size: 11.5))
                                            .foregroundStyle(.tertiary)
                                    }
                                }
                                .frame(width: 44, alignment: .leading)

                                // Low temperature
                                Text(day.low.map { store.formatter.temperature($0.median) } ?? "—")
                                    .font(.system(size: 13.5, weight: .regular))
                                    .monospacedDigit()
                                    .foregroundStyle(.secondary)
                                    .frame(width: 34, alignment: .trailing)

                                // Temperature range bar
                                GeometryReader { geo in
                                    let lowFrac = CGFloat(((day.low?.median ?? weekMin) - weekMin) / span)
                                    let highFrac = CGFloat(((day.high?.median ?? weekMax) - weekMin) / span)
                                    let left = max(0, min(lowFrac, 1)) * geo.size.width
                                    let barW = max(8, (max(highFrac - lowFrac, 0.04)) * geo.size.width)
                                    ZStack(alignment: .leading) {
                                        Capsule()
                                            .fill(IOSTheme.subtleFill(scheme))
                                            .frame(height: 5)
                                        Capsule()
                                            .fill(
                                                LinearGradient(
                                                    colors: [Color(hex: 0x38BDF8), Color(hex: 0xF5BE41), Color(hex: 0xFF7B48)],
                                                    startPoint: .leading,
                                                    endPoint: .trailing
                                                )
                                            )
                                            .frame(width: min(barW, geo.size.width - left), height: 5)
                                            .offset(x: left)
                                    }
                                    .frame(maxHeight: .infinity, alignment: .center)
                                }
                                .frame(height: 18)

                                // High temperature
                                Text(day.high.map { store.formatter.temperature($0.median) } ?? "—")
                                    .font(.system(size: 13.5, weight: .semibold))
                                    .monospacedDigit()
                                    .foregroundStyle(.primary)
                                    .frame(width: 34, alignment: .trailing)

                                Image(systemName: isExpanded ? "chevron.up" : "chevron.down")
                                    .font(.system(size: 10, weight: .semibold))
                                    .foregroundStyle(.tertiary)
                            }
                            .padding(.vertical, 10)
                            .contentShape(Rectangle())
                        }
                        .buttonStyle(.plain)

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

    private func expandedDayDetail(_ day: DailyOutlook, index: Int, isChartFocused: Bool) -> some View {
        VStack(alignment: .leading, spacing: 10) {
            if day.sparkline.count >= 2 {
                daySparklineCanvas(day.sparkline)
                    .frame(height: 56)
            }

            HStack {
                if let precip = day.precipitation, precip >= 0.05 {
                    Text("Precip ~\(store.formatter.precipitation(precip))")
                        .font(.system(size: 12))
                        .foregroundStyle(.secondary)
                        .monospacedDigit()
                }
                if let high = day.high, high.spread >= 1 {
                    Text("High spread ±\(store.formatter.delta(high.spread / 2, metric: .temperature))")
                        .font(.system(size: 12))
                        .foregroundStyle(.secondary)
                        .monospacedDigit()
                }
                Spacer()
                Button {
                    store.toggleDaySelection(at: index)
                } label: {
                    Text(isChartFocused ? "Unfocus chart" : "Inspect in chart")
                        .font(.system(size: 12, weight: .semibold))
                        .foregroundStyle(IOSTheme.accent(scheme))
                }
                .buttonStyle(.plain)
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
                                    Text(model.shortName)
                                        .font(.system(size: 11, weight: .medium))
                                        .foregroundStyle(.secondary)
                                    if let lo = item.lowTempC, let hi = item.highTempC {
                                        Text("\(store.formatter.temperature(lo))/\(store.formatter.temperature(hi))")
                                            .font(.system(size: 11, weight: .semibold))
                                            .monospacedDigit()
                                    }
                                }
                                .padding(.horizontal, 8)
                                .padding(.vertical, 4)
                                .background(
                                    Capsule().fill(IOSTheme.subtleFill(scheme))
                                )
                            }
                        }
                    }
                }
            }
        }
        .padding(12)
        .background(
            RoundedRectangle(cornerRadius: 10, style: .continuous)
                .fill(IOSTheme.elevated(scheme))
        )
    }

    private func daySparklineCanvas(_ points: [DailySparklinePoint]) -> some View {
        let temps = points.flatMap { [$0.tempMin, $0.tempMax, $0.tempMedian].compactMap { $0 } }
        let lo = (temps.min() ?? 0) - 1
        let hi = (temps.max() ?? 20) + 1
        let span = max(hi - lo, 1)
        let rainColor = IOSTheme.rain(scheme)

        return Canvas { context, size in
            let n = max(points.count - 1, 1)
            func px(_ i: Int) -> CGFloat { CGFloat(i) / CGFloat(n) * size.width }
            func py(_ temp: Double) -> CGFloat { size.height - 6 - CGFloat((temp - lo) / span) * (size.height - 12) }

            var upper: [CGPoint] = []
            var lower: [CGPoint] = []
            var median: [CGPoint] = []
            for (i, pt) in points.enumerated() {
                if let mx = pt.tempMax, let mn = pt.tempMin {
                    upper.append(CGPoint(x: px(i), y: py(mx)))
                    lower.append(CGPoint(x: px(i), y: py(mn)))
                }
                if let med = pt.tempMedian {
                    median.append(CGPoint(x: px(i), y: py(med)))
                }
                if pt.precipMedianMm >= 0.1 {
                    let h = min(CGFloat(pt.precipMedianMm / 4.0) * 18, 18)
                    let rect = CGRect(x: px(i) - 2, y: size.height - h, width: 4, height: h)
                    context.fill(Path(roundedRect: rect, cornerRadius: 1), with: .color(rainColor.opacity(0.45)))
                }
            }

            if upper.count >= 2 {
                var band = Path()
                band.move(to: upper[0])
                for p in upper.dropFirst() { band.addLine(to: p) }
                for p in lower.reversed() { band.addLine(to: p) }
                band.closeSubpath()
                context.fill(band, with: .color((scheme == .dark ? Color.white : Color.black).opacity(0.10)))
            }
            if median.count >= 2 {
                var line = Path()
                line.move(to: median[0])
                for p in median.dropFirst() { line.addLine(to: p) }
                context.stroke(line, with: .color(scheme == .dark ? .white : .black), style: StrokeStyle(lineWidth: 2, lineCap: .round, lineJoin: .round))
            }
        }
    }

    private func dayLabel(index: Int, date: Date) -> String {
        if index == 0 { return "Today" }
        if index == 1 { return "Tomorrow" }
        return store.timeLabels.weekday(date)
    }
}
