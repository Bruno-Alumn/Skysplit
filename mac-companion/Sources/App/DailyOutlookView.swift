// SPDX-License-Identifier: LGPL-3.0-only
import SwiftUI

/// 7-day "Days ahead" outlook with shared-scale thermal range bars and interactive inline
/// multi-model envelope sparkline expansion (temperature spread band, per-hour agreement ribbon,
/// daily rain/snow split bar, per-model breakdown, and 1-click focus in the main chart).
struct DailyOutlookSection: View {
    @ObservedObject var store: WeatherStore

    @Environment(\.colorScheme) private var scheme
    @Environment(\.colorSchemeContrast) private var contrast
    @Environment(\.displayAccessibility) private var displayAccessibility
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    private var effectiveContrast: ColorSchemeContrast {
        displayAccessibility?.resolvedContrast(contrast) ?? contrast
    }

    var body: some View {
        let days = store.days
        if !days.isEmpty {
            let hairlineColor = Theme.border(scheme, contrast: effectiveContrast)
            let hairlineSize: CGFloat = effectiveContrast == .increased ? 1 : 0.5

            VStack(spacing: 6) {
                HStack(alignment: .firstTextBaseline, spacing: 6) {
                    SectionEyebrow("Days ahead")
                    Spacer(minLength: 6)
                    if let tomorrow = store.tomorrowDelta {
                        Text(tomorrow.text(store.formatter))
                            .font(.system(size: 11))
                            .monospacedDigit()
                            .foregroundStyle(effectiveContrast == .increased ? Color.primary.opacity(0.80) : Color.secondary)
                    }
                }
                .lineLimit(1)

                VStack(spacing: 0) {
                    let scale = Self.scale(of: days)
                    ForEach(Array(days.enumerated()), id: \.element.hours.lowerBound) { index, day in
                        let isExpanded = store.expandedDayIndex == index
                        let isChartFocused = store.selectedDayIndex == index
                        VStack(spacing: 0) {
                            DayRow(
                                day: day,
                                scale: scale,
                                isExpanded: isExpanded,
                                isChartFocused: isChartFocused,
                                contrast: effectiveContrast,
                                demoFocusTarget: index == 0 ? .dailyRowFirst : nil,
                                formatter: store.formatter,
                                labels: store.timeLabels
                            ) {
                                let next: Int? = isExpanded ? nil : index
                                if reduceMotion {
                                    store.expandedDayIndex = next
                                } else {
                                    withAnimation(.easeInOut(duration: 0.16)) {
                                        store.expandedDayIndex = next
                                    }
                                }
                            }

                            if isExpanded {
                                Rectangle()
                                    .fill(hairlineColor)
                                    .frame(height: hairlineSize)
                                    .padding(.horizontal, 8)

                                DayExpandedEnvelopePanel(
                                    day: day,
                                    isChartFocused: isChartFocused,
                                    formatter: store.formatter,
                                    labels: store.timeLabels,
                                    contrast: effectiveContrast
                                ) {
                                    store.toggleDaySelection(at: index)
                                }
                                .transition(.opacity)

                                if index + 1 < days.count {
                                    Rectangle()
                                        .fill(hairlineColor)
                                        .frame(height: hairlineSize)
                                        .padding(.horizontal, 8)
                                }
                            }
                        }
                    }
                }
                .padding(4)
                .card()
            }
        }
    }

    /// Shared by all rows, so that bars can be compared. In °C.
    private static func scale(of days: [DailyOutlook]) -> ClosedRange<Double>? {
        guard let lower = days.compactMap({ $0.low?.min }).min(), let upper = days.compactMap({ $0.high?.max }).max()
        else { return nil }
        return lower...upper
    }
}

/// Clicking a day expands its inline multi-model envelope sparkline drawer.
private struct DayRow: View {
    let day: DailyOutlook
    let scale: ClosedRange<Double>?
    let isExpanded: Bool
    let isChartFocused: Bool
    let contrast: ColorSchemeContrast
    var demoFocusTarget: FocusDemoTarget? = nil
    let formatter: UnitFormatter
    let labels: TimeLabels
    let onTap: () -> Void

    @Environment(\.colorScheme) private var scheme
    @State private var isHovered = false

    private var isIncreasedContrast: Bool { contrast == .increased }
    @Environment(\.layoutDirection) private var layoutDirection
    private var mutedInk: Color { isIncreasedContrast ? Color.primary.opacity(0.80) : Color.secondary }

    var body: some View {
        Button(action: onTap) {
            HStack(spacing: 8) {
                name.frame(width: 72, alignment: .leading)
                dot
                rain.frame(width: 38, alignment: .leading)
                Text(day.low.map { formatter.temperature($0.median) } ?? "–")
                    .foregroundStyle(mutedInk)
                    .minimumScaleFactor(0.85)
                    .frame(width: 38, alignment: .trailing)
                bar
                Text(day.high.map { formatter.temperature($0.median) } ?? "–")
                    .fontWeight(.semibold)
                    .minimumScaleFactor(0.85)
                    .frame(width: 38, alignment: .trailing)
                Image(systemName: isExpanded ? "chevron.up" : (isChartFocused ? "checkmark.circle.fill" : "chevron.down"))
                    .font(.system(size: isChartFocused && !isExpanded ? 11 : 9, weight: .semibold))
                    .foregroundStyle(
                        isChartFocused
                            ? Theme.accent(scheme)
                            : mutedInk.opacity(isExpanded || isHovered ? 0.95 : (isIncreasedContrast ? 0.78 : 0.50))
                    )
                    .frame(width: 12)
            }
            .font(.system(size: 12))
            .monospacedDigit()
            .lineLimit(1)
            .padding(.leading, 8)
            .padding(.trailing, 6)
            .frame(height: 30)
            .background(
                RoundedRectangle(cornerRadius: Theme.controlRadius, style: .continuous)
                    .fill(
                        isChartFocused
                            ? Theme.accent(scheme).opacity(scheme == .dark ? 0.18 : 0.10)
                            : Color.primary.opacity(isHovered ? 0.05 : 0)
                    )
            )
            .overlay(
                RoundedRectangle(cornerRadius: Theme.controlRadius, style: .continuous)
                    .strokeBorder(Theme.accent(scheme).opacity(isChartFocused ? 0.9 : 0), lineWidth: isIncreasedContrast ? 1.25 : 1)
            )
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .keyboardFocusRing(cornerRadius: Theme.controlRadius, demoTarget: demoFocusTarget)
        .onHover { isHovered = $0 }
        .help(([dayName] + details + [isExpanded ? "Click to collapse" : "Click to expand multi-model sparkline"]).joined(separator: "\n"))
        .accessibilityLabel(([dayName] + details).joined(separator: ", "))
        .accessibilityValue(isExpanded ? "Expanded" : "Collapsed")
        .accessibilityHint(isExpanded ? "Click to collapse day breakdown" : "Click to expand multi-model sparkline")
        .accessibilityAddTraits(isChartFocused ? .isSelected : [])
    }

    private var isToday: Bool { day.hours.lowerBound == 0 }

    /// The forecast stops before the end of the day, whose high and low may be yet to come.
    private var isCut: Bool { labels.isSameDay(day.start, day.end) }

    private var name: some View {
        HStack(alignment: .firstTextBaseline, spacing: 4) {
            Text(isToday ? "Today" : labels.weekday(day.start))
                .fontWeight(isExpanded || isChartFocused ? .semibold : .medium)
                .minimumScaleFactor(0.8)
            if isCut {
                Text("to \(labels.time(day.end))")
                    .font(.system(size: 9.5))
                    .foregroundStyle(mutedInk)
                    .minimumScaleFactor(0.8)
            }
        }
    }

    /// The tooltip and VoiceOver name the level, as color alone doesn't tell it to everyone.
    private var dot: some View {
        ZStack {
            if let confidence = day.confidence {
                Circle().fill(Theme.color(for: confidence, scheme: scheme))
            } else {
                Circle().strokeBorder(mutedInk, lineWidth: isIncreasedContrast ? 1.25 : 1)
            }
        }
        .frame(width: 8, height: 8)
    }

    @ViewBuilder
    private var rain: some View {
        if let rain = day.rain {
            HStack(spacing: 3) {
                Image(systemName: rain.rainyModels > 0 ? "drop.fill" : "drop")
                    .font(.system(size: 9, weight: .semibold))
                    .foregroundStyle(rain.rainyModels > 0 ? Theme.rain(scheme) : mutedInk)
                Text("\(rain.rainyModels)/\(rain.totalModels)")
                    .font(.system(size: 11))
                    .foregroundStyle(rain.rainyModels > 0 ? Color.primary : mutedInk)
            }
            .opacity(rain.rainyModels > 0 ? 1 : (isIncreasedContrast ? 0.85 : 0.60))
        } else {
            Text("–").foregroundStyle(mutedInk)
        }
    }

    private var bar: some View {
        GeometryReader { proxy in
            if let low = day.low, let high = day.high, let scale {
                let width = proxy.size.width
                let accent = Theme.accent(scheme)
                Capsule()
                    .fill(Color.primary.opacity(isIncreasedContrast ? 0.16 : 0.06))
                segment(low.min, high.max, scale, width)
                    .fill(accent.opacity(isIncreasedContrast ? (scheme == .dark ? 0.42 : 0.34) : (scheme == .dark ? 0.28 : 0.20)))
                segment(low.median, high.median, scale, width).fill(accent)
            }
        }
        .frame(height: 6)
    }

    private func segment(_ from: Double, _ to: Double, _ scale: ClosedRange<Double>, _ width: CGFloat) -> Path {
        guard width > 0 else { return Path() }
        let span = max(scale.upperBound - scale.lowerBound, 0.1)
        // A day whose temperature hardly changes still gets a dot, clamped to available width.
        let rawLength = width * max(to - from, 0) / span
        let length = min(max(rawLength, min(6, width)), width)
        let rawX = min(max(width * (from - scale.lowerBound) / span, 0), max(width - length, 0))
        let x = layoutDirection == .rightToLeft ? max(width - length - rawX, 0) : rawX
        return Path(roundedRect: CGRect(x: x, y: 0, width: length, height: 6), cornerRadius: 3)
    }

    // MARK: Words

    private var dayName: String {
        let name = isToday ? "Rest of today" : labels.weekday(day.start)
        return isCut ? "\(name) until \(labels.time(day.end))" : name
    }

    private var details: [String] {
        var details = [day.confidence.map { "\($0.label) agreement" } ?? "One model, nothing to compare"]
        if let rain = day.rain {
            let amount = day.precipitation.map { ", \(formatter.detailed($0, metric: .rain))" } ?? ""
            details.append("\(UnitFormatter.modelsSeeRain(rain.rainyModels, of: rain.totalModels))\(amount)")
        }
        if let low = day.low { details.append("Low \(values(low))") }
        if let high = day.high { details.append("High \(values(high))") }
        return details
    }

    /// "12.3° (11.0° to 13.4°)"
    private func values(_ envelope: Envelope) -> String {
        let median = formatter.temperature(envelope.median, decimals: 1)
        guard envelope.count >= 2 else { return median }
        return "\(median) (\(formatter.temperature(envelope.min, decimals: 1))"
            + " to \(formatter.temperature(envelope.max, decimals: 1)))"
    }
}

// MARK: - Expanded Multi-Model Envelope Sparkline Panel

private struct DayExpandedEnvelopePanel: View {
    let day: DailyOutlook
    let isChartFocused: Bool
    let formatter: UnitFormatter
    let labels: TimeLabels
    let contrast: ColorSchemeContrast
    let onToggleFocusChart: () -> Void

    @Environment(\.colorScheme) private var scheme

    private var isToday: Bool { day.hours.lowerBound == 0 }

    private var maxSpreadC: Double {
        max(day.high?.spread ?? 0, day.low?.spread ?? 0)
    }

    var body: some View {
        let fullTitle = isToday ? "Today" : labels.weekday(day.start)
        let spreadText: String? = maxSpreadC >= 0.05
            ? "\(UnitFormatter.fixed(formatter.temperature.convertDelta(maxSpreadC), 1))° spread"
            : nil

        VStack(alignment: .leading, spacing: 7) {
            // Header strip: Agreement + spread (without duplicating the day name above) + Focus chart button
            HStack(spacing: 6) {
                if let conf = day.confidence {
                    Circle()
                        .fill(Theme.color(for: conf, scheme: scheme))
                        .frame(width: 6.5, height: 6.5)
                        .accessibilityHidden(true)
                }
                let headerText: String = {
                    var parts: [String] = []
                    if let conf = day.confidence { parts.append("\(conf.label) agreement") }
                    if let spreadText { parts.append(spreadText) }
                    return parts.isEmpty ? "Multi-model breakdown" : parts.joined(separator: " · ")
                }()
                Text(headerText)
                    .font(.system(size: 10.5, weight: .medium))
                    .monospacedDigit()
                    .foregroundStyle(.primary)
                    .lineLimit(1)

                Spacer(minLength: 4)

                Button(action: onToggleFocusChart) {
                    Text(isChartFocused ? "Back to 48\u{00A0}h" : "Focus chart")
                        .font(.system(size: 10, weight: .medium))
                        .foregroundStyle(
                            isChartFocused
                                ? Theme.accent(scheme)
                                : (contrast == .increased ? Color.primary.opacity(0.86) : Color.secondary)
                        )
                        .padding(.horizontal, 7)
                        .padding(.vertical, 2.5)
                        .background(
                            RoundedRectangle(cornerRadius: Theme.controlRadius, style: .continuous)
                                .fill(
                                    isChartFocused
                                        ? Theme.accent(scheme).opacity(scheme == .dark ? 0.18 : 0.10)
                                        : Theme.innerWash(scheme)
                                )
                        )
                        .overlay(
                            RoundedRectangle(cornerRadius: Theme.controlRadius, style: .continuous)
                                .strokeBorder(
                                    isChartFocused
                                        ? Theme.accent(scheme).opacity(contrast == .increased ? 0.75 : 0.45)
                                        : Theme.border(scheme, contrast: contrast),
                                    lineWidth: contrast == .increased ? 1 : 0.5
                                )
                        )
                }
                .buttonStyle(.plain)
                .keyboardFocusRing(cornerRadius: Theme.controlRadius, demoTarget: .dailyFocusChart)
                .help(isChartFocused ? "Return main chart to next 48 hours" : "Focus main chart and hourly table on this day")
                .accessibilityLabel(isChartFocused ? "Return main chart to next 48 hours" : "Focus main chart on \(fullTitle)")
            }

            if day.sparkline.count >= 2 {
                DailyEnvelopeSparklineCanvas(
                    sparkline: day.sparkline,
                    formatter: formatter,
                    labels: labels,
                    dayTitle: fullTitle,
                    scheme: scheme,
                    contrast: contrast
                )
            }

            DayPrecipitationSplitView(day: day, formatter: formatter, scheme: scheme, contrast: contrast)

            if !day.modelSummaries.isEmpty {
                DayModelSummaryGrid(
                    summaries: day.modelSummaries,
                    formatter: formatter,
                    scheme: scheme,
                    contrast: contrast
                )
            }
        }
        .padding(.horizontal, 8)
        .padding(.vertical, 8)
    }
}

private struct DailyEnvelopeSparklineCanvas: View {
    let sparkline: [DailySparklinePoint]
    let formatter: UnitFormatter
    let labels: TimeLabels
    let dayTitle: String
    let scheme: ColorScheme
    let contrast: ColorSchemeContrast

    private var snowColor: Color {
        scheme == .dark ? Color(hex: 0x9ACCF8) : Color(hex: 0x5D92C2)
    }

    var body: some View {
        let increased = contrast == .increased
        let axisInk: Color = increased ? Color.primary.opacity(0.82) : Color.secondary
        let minT = sparkline.compactMap { pt -> Double? in
            let v = pt.tempMin ?? pt.tempMedian
            return v.flatMap { $0.isFinite ? $0 : nil }
        }.min()
        let maxT = sparkline.compactMap { pt -> Double? in
            let v = pt.tempMax ?? pt.tempMedian
            return v.flatMap { $0.isFinite ? $0 : nil }
        }.max()

        if let lo = minT, let hi = maxT, lo.isFinite, hi.isFinite {
            let safeHi = max(hi, lo + 1.5)
            let maxPrecip = sparkline.compactMap { pt -> Double? in
                let m = pt.precipMedianMm.isFinite ? pt.precipMedianMm : 0
                let x = pt.precipMaxMm.isFinite ? pt.precipMaxMm * 0.5 : 0
                return max(m, x)
            }.max() ?? 0
            let spoken = "\(dayTitle) hourly multi-model temperature envelope spanning \(formatter.temperature(lo)) to \(formatter.temperature(safeHi))."

            Canvas { context, size in
                guard size.width > 24, size.height > 24 else { return }

                let hiLabel = context.resolve(Text(formatter.temperature(safeHi)).font(.system(size: 9, weight: .medium)).monospacedDigit().styled(axisInk))
                let loLabel = context.resolve(Text(formatter.temperature(lo)).font(.system(size: 9, weight: .medium)).monospacedDigit().styled(axisInk))
                let maxAxisW = max(
                    hiLabel.measure(in: CGSize(width: 80, height: 20)).width,
                    loLabel.measure(in: CGSize(width: 80, height: 20)).width
                )
                let axisLabelW: CGFloat = max(32, ceil(maxAxisW) + 6)
                let padRight: CGFloat = 4
                let agreementH: CGFloat = 3.5
                let padTop: CGFloat = agreementH + 5
                let axisBottomH: CGFloat = 13
                let plotLeft = axisLabelW
                let plotW = max(size.width - plotLeft - padRight, 10)
                let plotBottom = max(size.height - axisBottomH, padTop + 10)
                let plotH = max(plotBottom - padTop, 10)

                let span = max(safeHi - lo, 1.0)
                let n = sparkline.count
                let stepX = n > 1 ? plotW / CGFloat(n - 1) : plotW

                func xFor(_ idx: Int) -> CGFloat { plotLeft + CGFloat(idx) * stepX }
                func yFor(_ temp: Double) -> CGFloat {
                    let safe = temp.isFinite ? temp : lo
                    let frac = CGFloat(min(max((safe - lo) / span, 0), 1))
                    return plotBottom - frac * plotH
                }

                // Per-hour agreement ribbon along top
                let segW = max(plotW / CGFloat(n), 2)
                for (i, pt) in sparkline.enumerated() {
                    let color = pt.confidence.map { Theme.color(for: $0, scheme: scheme) } ?? Color.secondary
                    let rect = CGRect(x: plotLeft + CGFloat(i) * segW + 0.5, y: 0.5, width: max(segW - 1, 1), height: agreementH - 0.5)
                    context.fill(
                        Path(roundedRect: rect, cornerRadius: 1.5),
                        with: .color(color.opacity(increased ? 0.90 : (scheme == .dark ? 0.72 : 0.62)))
                    )
                }

                // Top & bottom subtle hairlines
                var grid = Path()
                grid.move(to: CGPoint(x: plotLeft, y: padTop))
                grid.addLine(to: CGPoint(x: size.width - padRight, y: padTop))
                grid.move(to: CGPoint(x: plotLeft, y: plotBottom))
                grid.addLine(to: CGPoint(x: size.width - padRight, y: plotBottom))
                context.stroke(
                    grid,
                    with: .color(increased ? Theme.border(scheme, contrast: .increased) : .primary.opacity(0.10)),
                    lineWidth: increased ? 1.0 : 0.5
                )

                // 0°C freezing line when crossed
                if lo + 0.2 < 0, safeHi - 0.2 > 0 {
                    let zy = yFor(0)
                    var zeroLine = Path()
                    zeroLine.move(to: CGPoint(x: plotLeft, y: zy))
                    zeroLine.addLine(to: CGPoint(x: size.width - padRight, y: zy))
                    context.stroke(zeroLine, with: .color(snowColor.opacity(increased ? 0.80 : 0.55)), style: StrokeStyle(lineWidth: increased ? 1.0 : 0.8, dash: [3.5, 3.5]))
                }

                // Baseline rain / snow micro-bars
                if maxPrecip >= 0.08 {
                    let maxBarH = plotH * 0.34
                    let barW = min(max(stepX * 0.52, 2), 5.5)
                    for (i, pt) in sparkline.enumerated() where pt.precipMedianMm.isFinite && pt.precipMedianMm >= 0.08 {
                        let intensity = CGFloat(min(max(pt.precipMedianMm / max(maxPrecip, 2.5), 0), 1).squareRoot())
                        let bh = min(max(maxBarH * (0.22 + 0.78 * intensity), 2.5), plotH)
                        let cx = xFor(i)
                        let bx = min(max(cx - barW / 2, plotLeft), size.width - padRight - barW)
                        let snowFrac = pt.snowFraction.isFinite ? pt.snowFraction : 0
                        let col = snowFrac >= 0.5 ? snowColor : Theme.rain(scheme)
                        let rect = CGRect(x: bx, y: plotBottom - bh, width: barW, height: bh)
                        context.fill(Path(roundedRect: rect, cornerRadius: barW / 2), with: .color(col.opacity(increased ? 0.78 : (scheme == .dark ? 0.58 : 0.48))))
                    }
                }

                // Multi-model min..max temperature spread envelope band (broken cleanly across missing hours)
                var bandRun: [(idx: Int, hi: Double, lo: Double)] = []
                func flushBand() {
                    defer { bandRun = [] }
                    guard bandRun.count >= 2 else { return }
                    var band = Path()
                    band.move(to: CGPoint(x: xFor(bandRun[0].idx), y: yFor(bandRun[0].hi)))
                    for item in bandRun.dropFirst() {
                        band.addLine(to: CGPoint(x: xFor(item.idx), y: yFor(item.hi)))
                    }
                    for item in bandRun.reversed() {
                        band.addLine(to: CGPoint(x: xFor(item.idx), y: yFor(item.lo)))
                    }
                    band.closeSubpath()
                    let bandOpacity: Double = increased
                        ? (scheme == .dark ? 0.24 : 0.16)
                        : (scheme == .dark ? 0.14 : 0.09)
                    context.fill(band, with: .color(.primary.opacity(bandOpacity)))
                }
                for (i, pt) in sparkline.enumerated() {
                    if let hiVal = pt.tempMax ?? pt.tempMedian,
                       let loVal = pt.tempMin ?? pt.tempMedian,
                       hiVal.isFinite, loVal.isFinite, hiVal > loVal + 1e-6 {
                        bandRun.append((i, hiVal, loVal))
                    } else {
                        flushBand()
                    }
                }
                flushBand()

                // Thermal-tinted consensus median curve (broken cleanly across missing hours, dot on lonely points)
                let loColor = thermalColor(lo)
                let hiColor = thermalColor(safeHi)
                let gradient = GraphicsContext.Shading.linearGradient(
                    Gradient(colors: [hiColor, loColor]),
                    startPoint: CGPoint(x: 0, y: padTop),
                    endPoint: CGPoint(x: 0, y: plotBottom)
                )
                var line = Path()
                var runLen = 0
                var runFirst: CGPoint?
                var lonelyDots: [CGPoint] = []
                func flushLineRun() {
                    if runLen == 1, let pt = runFirst { lonelyDots.append(pt) }
                    runLen = 0
                    runFirst = nil
                }
                for (i, pt) in sparkline.enumerated() {
                    guard let med = pt.tempMedian, med.isFinite else {
                        flushLineRun()
                        continue
                    }
                    let p = CGPoint(x: xFor(i), y: yFor(med))
                    if runLen == 0 {
                        line.move(to: p)
                        runFirst = p
                    } else {
                        line.addLine(to: p)
                    }
                    runLen += 1
                }
                flushLineRun()
                context.stroke(
                    line,
                    with: gradient,
                    style: StrokeStyle(lineWidth: increased ? 2.1 : 1.8, lineCap: .round, lineJoin: .round)
                )
                for dot in lonelyDots {
                    context.fill(Path(ellipseIn: CGRect(x: dot.x - 1.8, y: dot.y - 1.8, width: 3.6, height: 3.6)), with: gradient)
                }

                // Y-axis labels
                context.draw(hiLabel, at: CGPoint(x: axisLabelW - 4, y: padTop), anchor: .topTrailing)
                context.draw(loLabel, at: CGPoint(x: axisLabelW - 4, y: plotBottom), anchor: .bottomTrailing)

                // X-axis hour ticks
                let last = n - 1
                let tickIndices: [Int]
                if last <= 3 {
                    tickIndices = Array(Set([0, last])).sorted()
                } else if last <= 8 {
                    tickIndices = Array(Set([0, last / 2, last])).sorted()
                } else {
                    tickIndices = Array(Set([0, last / 3, (last * 2) / 3, last])).sorted()
                }
                let tickY = plotBottom + 2
                for idx in tickIndices {
                    let text = context.resolve(
                        Text(labels.hour(sparkline[idx].time))
                            .font(.system(size: 9, weight: .medium))
                            .monospacedDigit()
                            .styled(axisInk)
                    )
                    let anchor: UnitPoint = idx == 0 ? .topLeading : (idx == last ? .topTrailing : .top)
                    let x = idx == 0 ? plotLeft : (idx == last ? size.width - padRight : xFor(idx))
                    context.draw(text, at: CGPoint(x: x, y: tickY), anchor: anchor)
                }
            }
            .environment(\.layoutDirection, .leftToRight)
            .frame(height: 70)
            .accessibilityElement(children: .ignore)
            .accessibilityLabel(spoken)
        }
    }

    private func thermalColor(_ celsius: Double) -> Color {
        if celsius <= 2 { return scheme == .dark ? Color(hex: 0x4F9DFF) : Color(hex: 0x2F7DE1) }
        if celsius <= 11 { return scheme == .dark ? Color(hex: 0x3CC6CF) : Color(hex: 0x22A6B3) }
        if celsius <= 20 { return scheme == .dark ? Color(hex: 0xF5BE41) : Color(hex: 0xD49312) }
        if celsius <= 28 { return scheme == .dark ? Color(hex: 0xFF8148) : Color(hex: 0xEC6A2C) }
        return scheme == .dark ? Color(hex: 0xFF5068) : Color(hex: 0xC9243F)
    }
}

private struct DayPrecipitationSplitView: View {
    let day: DailyOutlook
    let formatter: UnitFormatter
    let scheme: ColorScheme
    let contrast: ColorSchemeContrast

    private var isIncreasedContrast: Bool { contrast == .increased }
    @Environment(\.layoutDirection) private var layoutDirection
    private var mutedInk: Color { isIncreasedContrast ? Color.primary.opacity(0.80) : Color.secondary }

    private var snowColor: Color {
        scheme == .dark ? Color(hex: 0x9ACCF8) : Color(hex: 0x5D92C2)
    }

    private var snowHatchColor: Color {
        scheme == .dark ? Color.black.opacity(0.42) : Color.white.opacity(0.55)
    }

    var body: some View {
        let rainyCount = day.rain?.rainyModels ?? 0
        let totalCount = day.rain?.totalModels ?? day.modelSummaries.count

        if !day.hasAccumulation && rainyCount == 0 {
            HStack(spacing: 4) {
                Image(systemName: "drop")
                    .font(.system(size: 9))
                    .foregroundStyle(mutedInk)
                    .accessibilityHidden(true)
                Text(totalCount == 1 ? "1 model dry" : (totalCount > 1 ? "All \(totalCount) models dry" : "Dry"))
                    .font(.system(size: 10))
                    .foregroundStyle(mutedInk)
            }
        } else {
            let env = day.precipitationEnvelope
            let medianMm = env?.median ?? day.precipitation ?? 0
            let totalText = formatter.precipitation(medianMm)
            let rangeText: String? = (env.map { $0.count >= 2 && $0.max - $0.min >= 0.1 } == true)
                ? "(\(formatter.precipitation(env!.min, includeUnit: false))–\(formatter.precipitation(env!.max)))"
                : nil
            let rainText = day.hasRain ? "Rain \(formatter.precipitation(day.rainMm))" : nil
            let snowText = day.hasSnow
                ? "Snow ~\(formatter.snowDepth(day.estimatedSnowCm)) (\(formatter.precipitation(day.snowWaterEqMm)) liq.)"
                : nil

            VStack(alignment: .leading, spacing: 4) {
                HStack(alignment: .firstTextBaseline, spacing: 4) {
                    Text("Precipitation (\(UnitFormatter.modelRatio(rainyCount, of: totalCount)))")
                        .font(.system(size: 10, weight: .medium))
                        .monospacedDigit()
                        .foregroundStyle(mutedInk)
                    Spacer(minLength: 4)
                    Text(rangeText.map { "\(totalText) \($0)" } ?? totalText)
                        .font(.system(size: 10, weight: .semibold))
                        .monospacedDigit()
                        .foregroundStyle(.primary)
                }
                .lineLimit(1)

                if medianMm.isFinite && medianMm >= 0.05 {
                    Canvas { context, size in
                        let fullRect = CGRect(origin: .zero, size: size)
                        context.fill(
                            Path(roundedRect: fullRect, cornerRadius: size.height / 2),
                            with: .color(Color.primary.opacity(isIncreasedContrast ? 0.18 : 0.08))
                        )
                        let gap: CGFloat = (day.hasRain && day.hasSnow) ? 2 : 0
                        let usable = max(size.width - gap, 0)
                        let safeRain = day.rainShare.isFinite ? min(max(day.rainShare, 0), 1) : 0
                        let safeSnow = day.snowShare.isFinite ? min(max(day.snowShare, 0), 1) : 0
                        let rainW = usable * CGFloat(safeRain)
                        let snowW = usable * CGFloat(safeSnow)

                        let isRTL = layoutDirection == .rightToLeft
                        context.clip(to: Path(roundedRect: fullRect, cornerRadius: size.height / 2))
                        if rainW > 0.5 {
                            let rainX = isRTL ? size.width - rainW : 0
                            context.fill(Path(CGRect(x: rainX, y: 0, width: rainW, height: size.height)), with: .color(Theme.rain(scheme)))
                        }
                        if snowW > 0.5 {
                            let snowX: CGFloat = isRTL
                                ? max(size.width - (rainW > 0.5 ? rainW + gap : 0) - snowW, 0)
                                : (rainW > 0.5 ? rainW + gap : 0)
                            let snowRect = CGRect(x: snowX, y: 0, width: snowW, height: size.height)
                            context.fill(Path(snowRect), with: .color(snowColor))
                            var hatch = Path()
                            var x = snowX - size.height
                            while x < snowX + snowW + size.height {
                                hatch.move(to: CGPoint(x: x, y: size.height))
                                hatch.addLine(to: CGPoint(x: x + size.height, y: 0))
                                x += 5
                            }
                            context.clip(to: Path(snowRect))
                            context.stroke(hatch, with: .color(snowHatchColor), lineWidth: 1)
                        }
                    }
                    .frame(height: 4.5)
                    .accessibilityHidden(true)
                }

                HStack(spacing: 10) {
                    if let rainText {
                        HStack(spacing: 4) {
                            Circle().fill(Theme.rain(scheme)).frame(width: 5.5, height: 5.5)
                            Text(rainText)
                        }
                    }
                    if let snowText {
                        HStack(spacing: 4) {
                            RoundedRectangle(cornerRadius: 1.5, style: .continuous)
                                .fill(snowColor)
                                .frame(width: 5.5, height: 5.5)
                            Text(snowText)
                        }
                    }
                    if medianMm < 0.05, rangeText != nil {
                        Text("Minority wet signal across models")
                    }
                }
                .font(.system(size: 9.5))
                .monospacedDigit()
                .foregroundStyle(mutedInk)
                .lineLimit(1)
                .minimumScaleFactor(0.85)
            }
            .accessibilityElement(children: .combine)
            .accessibilityLabel(
                ["Daily precipitation median \(totalText)", rangeText.map { "range \($0)" }, rainText, snowText]
                    .compactMap { $0 }
                    .joined(separator: ". ")
            )
        }
    }
}

private struct DayModelSummaryGrid: View {
    let summaries: [DailyModelSummary]
    let formatter: UnitFormatter
    let scheme: ColorScheme
    let contrast: ColorSchemeContrast

    private var hasAnyRain: Bool {
        summaries.contains { ($0.totalPrecipMm ?? 0) >= 0.1 }
    }

    var body: some View {
        let hairline = Theme.border(scheme, contrast: contrast)
        let hairlineHeight: CGFloat = contrast == .increased ? 1 : 0.5
        let rowCount = (summaries.count + 1) / 2
        let reserveRainSlot = hasAnyRain

        VStack(spacing: 0) {
            Rectangle()
                .fill(hairline)
                .frame(height: hairlineHeight)
                .padding(.bottom, 2)

            ForEach(0..<rowCount, id: \.self) { row in
                if row > 0 {
                    Rectangle()
                        .fill(hairline.opacity(contrast == .increased ? 0.85 : 0.6))
                        .frame(height: hairlineHeight)
                }
                HStack(spacing: 10) {
                    let leftIdx = row * 2
                    let rightIdx = leftIdx + 1
                    modelCell(summaries[leftIdx], reserveRainSlot: reserveRainSlot)
                    if rightIdx < summaries.count {
                        modelCell(summaries[rightIdx], reserveRainSlot: reserveRainSlot)
                    } else {
                        Color.clear.frame(maxWidth: .infinity, minHeight: 1)
                    }
                }
                .padding(.vertical, 4)
            }
        }
    }

    private func modelCell(_ item: DailyModelSummary, reserveRainSlot: Bool) -> some View {
        let model = WeatherModel.named(item.modelID)
        let lo = item.lowTempC.map { formatter.temperature($0) } ?? "–"
        let hi = item.highTempC.map { formatter.temperature($0) } ?? "–"
        let rain: String? = item.totalPrecipMm.flatMap { mm in
            mm >= 0.1 ? formatter.precipitation(mm) : nil
        }
        let mutedInk: Color = contrast == .increased ? Color.primary.opacity(0.82) : Color.secondary

        return HStack(spacing: 4) {
            Circle()
                .fill(model?.color(scheme) ?? .secondary)
                .frame(width: 6, height: 6)
                .accessibilityHidden(true)
            Text(model?.shortName ?? item.modelID)
                .font(.system(size: 10.5, weight: .medium))
                .foregroundStyle(.primary)
                .lineLimit(1)
                .minimumScaleFactor(0.85)
            Spacer(minLength: 2)
            Text("\(lo)/\(hi)")
                .font(.system(size: 10.5))
                .monospacedDigit()
                .foregroundStyle(mutedInk)
                .lineLimit(1)
                .minimumScaleFactor(0.85)
                .fixedSize(horizontal: true, vertical: false)
            if reserveRainSlot {
                Text(rain ?? "–")
                    .font(.system(size: 9.5, weight: rain != nil ? .medium : .regular))
                    .monospacedDigit()
                    .foregroundStyle(rain != nil ? Theme.rain(scheme) : mutedInk.opacity(0.55))
                    .lineLimit(1)
                    .minimumScaleFactor(0.85)
                    .frame(width: 42, alignment: .trailing)
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .accessibilityElement(children: .combine)
        .accessibilityLabel(
            "\(model?.name ?? item.modelID), low \(lo), high \(hi)"
                + (rain.map { ", precipitation \($0)" } ?? "")
        )
    }
}
