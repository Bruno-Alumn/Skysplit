// SPDX-License-Identifier: LGPL-3.0-only
import SwiftUI
import UIKit

/// Atmosphere metrics, interactive 48-hour barometric pressure trend, interactive Daylight solar arc,
/// Moon phase, and Air Quality & Pollen — all live-synced with `store.scrubber`.
struct AtmosphereSolarView: View {
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    private enum ScrubAxis {
        case horizontal
        case vertical
    }

    @ObservedObject var store: IOSWeatherStore
    @ObservedObject private var scrubber: IOSScrubber

    @Environment(\.colorScheme) private var scheme
    @Environment(\.effectiveContrast) private var contrast
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize
    @Environment(\.layoutDirection) private var layoutDirection

    @State private var showPressureChart: Bool
    @State private var containerWidth: CGFloat = 0
    @State private var solarArcWidth: CGFloat = 0
    @State private var pressureChartWidth: CGFloat = 0
    @State private var solarScrubAxis: ScrubAxis?
    @State private var solarDragAnchor: (dayStart: Date, dayEnd: Date)?
    @State private var lastSolarDragEnd: Date = .distantPast
    @State private var pressureScrubAxis: ScrubAxis?
    @State private var lastPressureDragEnd: Date = .distantPast
    @State private var selectionFeedback = UISelectionFeedbackGenerator()

    init(store: IOSWeatherStore) {
        self.store = store
        self._scrubber = ObservedObject(wrappedValue: store.scrubber)
        self._showPressureChart = State(initialValue: store.demoExpandPressure)
    }

    private var gridColumnCount: Int {
        if dynamicTypeSize.isAccessibilitySize {
            return containerWidth >= 640 ? 2 : 1
        }
        if dynamicTypeSize >= .xxLarge {
            return containerWidth >= 640 ? 3 : 2
        }
        if containerWidth > 0 && containerWidth < 290 {
            return 2
        }
        return 3
    }

    private var useWideSecondarySplit: Bool {
        containerWidth >= 640 && !dynamicTypeSize.isAccessibilitySize
    }

    var body: some View {
        let activeComparison = store.activeChartComparison ?? store.comparison
        let hourCount = activeComparison.map { min($0.grid.size, $0.consensus.count) } ?? 0
        let scrubbedHour: Int? = hourCount > 0
            ? scrubber.scrubbedHour.flatMap { (0..<hourCount).contains($0) ? $0 : nil }
            : nil
        let activeHour = scrubbedHour ?? 0
        let isInspecting = scrubbedHour != nil
        let activeConsensus: Consensus? = (activeComparison != nil && activeHour < hourCount)
            ? activeComparison?.consensus[activeHour]
            : nil
        let activeHourDate: Date? = (activeComparison != nil && activeHour < hourCount)
            ? activeComparison?.grid.time(at: activeHour)
            : nil
        let referenceDate: Date = {
            guard let hourDate = activeHourDate else { return Date() }
            if isInspecting { return hourDate }
            let now = Date()
            return abs(now.timeIntervalSince(hourDate)) < 2 * secondsPerHour ? now : hourDate
        }()
        let activeSolar: SolarDay? = store.solarDay(at: referenceDate) ?? store.solar
        let activeElevationCurve: [Double] = activeSolar.map { store.solarElevationCurve(for: $0) } ?? []
        let activeMoon: MoonPhase = activeHourDate != nil ? store.moonPhase(at: referenceDate) : store.moon
        let activePressureTrend: PressureTrend? = {
            if let activeComparison {
                return ConsensusEngine.pressureTrend(in: activeComparison, at: activeHour)
            }
            return store.pressureTrend
        }()
        let activePressureHistory: PressureHistory48h? = store.activePressureHistory
        let activeAirQuality: AirQualityPoint? = {
            if let activeHourDate {
                return store.airQualityPoint(at: activeHourDate)
            }
            return store.currentAirQualityPoint
        }()

        VStack(alignment: .leading, spacing: IOSTheme.sectionSpacing) {
            if let consensus = activeConsensus {
                atmosphereSection(
                    consensus,
                    pressureTrend: activePressureTrend,
                    pressureHistory: activePressureHistory,
                    activeHour: activeHour,
                    isInspecting: isInspecting,
                    hourDate: activeHourDate
                )
            }
            let solarOwnsResetChip = activeConsensus == nil
            if useWideSecondarySplit, let solar = activeSolar, store.showAirQuality, let aq = activeAirQuality {
                HairlineDivider()
                HStack(alignment: .top, spacing: 28) {
                    solarAndMoonSection(
                        solar,
                        moon: activeMoon,
                        elevationCurve: activeElevationCurve,
                        comparison: activeComparison,
                        hourCount: hourCount,
                        isInspecting: isInspecting,
                        hourDate: activeHourDate,
                        showResetChip: solarOwnsResetChip
                    )
                    .frame(maxWidth: .infinity, alignment: .leading)
                    airQualitySection(aq)
                        .frame(maxWidth: .infinity, alignment: .leading)
                }
                .id("solar")
            } else {
                if let solar = activeSolar {
                    HairlineDivider()
                    solarAndMoonSection(
                        solar,
                        moon: activeMoon,
                        elevationCurve: activeElevationCurve,
                        comparison: activeComparison,
                        hourCount: hourCount,
                        isInspecting: isInspecting,
                        hourDate: activeHourDate,
                        showResetChip: solarOwnsResetChip
                    )
                    .id("solar")
                }
                if store.showAirQuality, let aq = activeAirQuality {
                    HairlineDivider()
                    airQualitySection(aq)
                        .id("air-quality")
                }
            }
        }
        .measureWidth($containerWidth)
    }

    // MARK: - Scrubbed Timestamp Pill

    @ViewBuilder
    private func scrubbedTimestampChip(_ date: Date) -> some View {
        let accent = IOSTheme.accent(scheme, contrast: contrast)
        let fillOpacity: Double = contrast == .increased
            ? (scheme == .dark ? 0.24 : 0.16)
            : (scheme == .dark ? 0.18 : 0.12)
        Button {
            scrubber.scrubbedHour = nil
            selectionFeedback.selectionChanged()
        } label: {
            HStack(spacing: 4) {
                Text(store.timeLabels.dayTime(date).nonBreakingWeatherUnits)
                    .font(.caption.weight(.semibold))
                    .monospacedDigit()
                    .lineLimit(1)
                    .minimumScaleFactor(0.85)
                Image(systemName: "xmark")
                    .font(.caption2.weight(.bold))
                    .imageScale(.small)
                    .accessibilityHidden(true)
            }
            .foregroundStyle(accent)
            .padding(.horizontal, 9)
            .padding(.vertical, 4)
            .background(
                Capsule()
                    .fill(accent.opacity(fillOpacity))
            )
            .overlay(
                Capsule()
                    .strokeBorder(
                        contrast == .increased ? accent.opacity(0.92) : Color.clear,
                        lineWidth: 1.25
                    )
            )
            .frame(minWidth: 44, minHeight: 44)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityLabel("Inspecting \(store.timeLabels.dayTime(date)). Double-tap to return to now.")
    }

    // MARK: - Atmosphere Metrics + 48h Pressure Chart

    private func atmosphereSection(
        _ c: Consensus,
        pressureTrend: PressureTrend?,
        pressureHistory: PressureHistory48h?,
        activeHour: Int,
        isInspecting: Bool,
        hourDate: Date?
    ) -> some View {
        let secondaryInk = IOSTheme.secondaryInk(scheme, contrast: contrast)
        let accent = IOSTheme.accent(scheme, contrast: contrast)
        let cols = Array(repeating: GridItem(.flexible(), spacing: 12, alignment: .topLeading), count: gridColumnCount)
        let titleView = Text("Atmosphere")
            .font(.footnote.weight(.semibold))
            .foregroundStyle(secondaryInk)
            .textCase(.uppercase)
            .tracking(0.5)
            .accessibilityAddTraits(.isHeader)

        return VStack(alignment: .leading, spacing: 6) {
            ViewThatFits(in: .horizontal) {
                HStack(spacing: 8) {
                    titleView.fixedSize(horizontal: true, vertical: false)
                    Spacer(minLength: 8)
                    if isInspecting, let hourDate {
                        scrubbedTimestampChip(hourDate)
                            .fixedSize(horizontal: true, vertical: false)
                    }
                }
                .frame(minHeight: 44)

                VStack(alignment: .leading, spacing: 4) {
                    titleView
                    if isInspecting, let hourDate {
                        scrubbedTimestampChip(hourDate)
                    }
                }
            }

            let hasPressureHistory = (pressureHistory?.points.count ?? 0) >= 2
            LazyVGrid(columns: cols, alignment: .leading, spacing: 14) {
                metricTile(
                    title: "Feels like",
                    value: c.apparentTemperature.flatMap { $0.isFinite ? store.formatter.temperature($0) : nil } ?? "—",
                    subtitle: c.envelopes[.temperature].flatMap { $0.median.isFinite ? "Actual \(store.formatter.temperature($0.median))" : nil }
                )
                metricTile(
                    title: "Humidity",
                    value: c.humidity.flatMap { $0.isFinite ? "\(Int($0.rounded()))%" : nil } ?? "—",
                    subtitle: c.dewPoint.flatMap { $0.isFinite ? "Dew \(store.formatter.temperature($0)) · \(UnitFormatter.dewPointComfort($0))" : nil },
                    accessibilityLabelOverride: AccessibilityFormatting.dewPointLabel(
                        dewPoint: c.dewPoint,
                        humidity: c.humidity,
                        formatter: store.formatter
                    )
                )
                metricTile(
                    title: "UV Index",
                    value: c.uvIndex.flatMap { $0.isFinite ? UnitFormatter.uvValue($0) : nil } ?? "—",
                    subtitle: c.uvIndex.flatMap { $0.isFinite ? UnitFormatter.uvCategory($0) : nil },
                    accessibilityLabelOverride: c.uvIndex.flatMap { uv in
                        uv.isFinite ? AccessibilityFormatting.uvLabel(uv: uv, peakUV: nil, peakUVTime: nil, isEstimated: false) : nil
                    }
                )
                metricTile(
                    title: "Wind",
                    value: c.envelopes[.wind].flatMap { $0.median.isFinite ? store.formatter.detailed($0.median, metric: .wind).nonBreakingWeatherUnits : nil } ?? "—",
                    subtitle: windSubtitle(c)
                )
                .id("wind")
                metricTile(
                    title: "Cloud cover",
                    value: c.envelopes[.clouds].flatMap { $0.median.isFinite ? "\(Int($0.median.rounded()))%" : nil } ?? "—",
                    subtitle: nil
                )
                Button {
                    guard hasPressureHistory else { return }
                    if reduceMotion {
                        showPressureChart.toggle()
                    } else {
                        withAnimation(.easeOut(duration: 0.18)) {
                            showPressureChart.toggle()
                        }
                    }
                } label: {
                    VStack(alignment: .leading, spacing: 2) {
                        let pressureTitle = Text("Pressure")
                            .font(.caption.weight(.medium))
                            .foregroundStyle(secondaryInk)
                            .lineLimit(1)
                        let pressureAction = Group {
                            if hasPressureHistory {
                                HStack(spacing: 3) {
                                    if pressureHistory?.hasRapidDrop == true {
                                        Circle()
                                            .fill(IOSTheme.warning(scheme, contrast: contrast))
                                            .frame(width: 6, height: 6)
                                            .accessibilityHidden(true)
                                    }
                                    Text(showPressureChart ? "Hide" : "48\u{00A0}h")
                                        .font(.caption2.weight(.semibold))
                                        .monospacedDigit()
                                    Image(systemName: showPressureChart ? "chevron.up" : "chevron.down")
                                        .font(.caption2.weight(.bold))
                                        .imageScale(.small)
                                        .accessibilityHidden(true)
                                }
                                .foregroundStyle(accent)
                                .lineLimit(1)
                                .fixedSize(horizontal: true, vertical: false)
                            }
                        }

                        ViewThatFits(in: .horizontal) {
                            HStack(alignment: .firstTextBaseline, spacing: 5) {
                                pressureTitle
                                    .fixedSize(horizontal: true, vertical: false)
                                pressureAction
                            }

                            VStack(alignment: .leading, spacing: 1) {
                                pressureTitle
                                pressureAction
                            }
                        }

                        Text(c.surfacePressure.flatMap { $0.isFinite ? store.formatter.pressure($0).nonBreakingWeatherUnits : nil } ?? "—")
                            .font(.headline.weight(.semibold))
                            .monospacedDigit()
                            .foregroundStyle(.primary)
                            .lineLimit(dynamicTypeSize >= .xxLarge ? nil : 1)
                            .minimumScaleFactor(0.85)
                            .fixedSize(horizontal: false, vertical: true)
                        if let trend = pressureTrend {
                            Text("\(trend.direction.label) \(store.formatter.pressureDelta(trend.deltaHpa, includeUnit: true))".nonBreakingWeatherUnits)
                                .font(.caption2)
                                .foregroundStyle(secondaryInk)
                                .monospacedDigit()
                                .lineLimit(dynamicTypeSize >= .xxLarge ? nil : 1)
                                .minimumScaleFactor(0.85)
                                .fixedSize(horizontal: false, vertical: true)
                        }
                    }
                    .frame(maxWidth: .infinity, minHeight: 54, alignment: .topLeading)
                    .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .disabled(!hasPressureHistory)
                .accessibilityElement(children: .ignore)
                .accessibilityLabel(AccessibilityFormatting.pressureLabel(
                    pressure: c.surfacePressure,
                    trend: pressureTrend,
                    hasRapidDrop: pressureHistory?.hasRapidDrop == true,
                    formatter: store.formatter
                ))
                .accessibilityHint(hasPressureHistory ? "Double-tap to \(showPressureChart ? "hide" : "show") 48-hour pressure chart." : "")
            }

            if showPressureChart, let history = pressureHistory, history.points.count >= 2 {
                pressureChartView(
                    history,
                    activeHour: activeHour,
                    isInspecting: isInspecting
                )
                .id("pressure")
            }
        }
    }

    private func windSubtitle(_ c: Consensus) -> String? {
        var parts: [String] = []
        if let dir = c.windDirection {
            parts.append(WindStream.compassPoint(dir))
        }
        if let gust = c.windGusts?.median {
            parts.append("Gusts \(store.formatter.detailed(gust, metric: .wind))".nonBreakingWeatherUnits)
        }
        return parts.isEmpty ? nil : parts.joined(separator: " · ")
    }

    private func metricTile(
        title: String,
        value: String,
        subtitle: String?,
        accessibilityLabelOverride: String? = nil
    ) -> some View {
        let secondaryInk = IOSTheme.secondaryInk(scheme, contrast: contrast)
        return VStack(alignment: .leading, spacing: 2) {
            Text(title)
                .font(.caption.weight(.medium))
                .foregroundStyle(secondaryInk)
            Text(value)
                .font(.headline.weight(.semibold))
                .monospacedDigit()
                .foregroundStyle(.primary)
                .lineLimit(dynamicTypeSize >= .xxLarge ? nil : 1)
                .minimumScaleFactor(0.85)
                .fixedSize(horizontal: false, vertical: true)
            if let subtitle {
                Text(subtitle)
                    .font(.caption2)
                    .foregroundStyle(secondaryInk)
                    .lineLimit(dynamicTypeSize >= .xxLarge ? nil : 1)
                    .minimumScaleFactor(0.85)
                    .fixedSize(horizontal: false, vertical: true)
            }
        }
        .frame(maxWidth: .infinity, alignment: .topLeading)
        .accessibilityElement(children: accessibilityLabelOverride != nil ? .ignore : .combine)
        .accessibilityLabel(accessibilityLabelOverride ?? [title, value, subtitle].compactMap { $0 }.joined(separator: ", "))
    }

    private func pressureChartView(
        _ history: PressureHistory48h,
        activeHour: Int,
        isInspecting: Bool
    ) -> some View {
        let validPoints = history.points.filter { $0.medianHpa.isFinite }
        let safeMin = history.minHpa.isFinite ? history.minHpa : 1000
        let safeMax = history.maxHpa.isFinite ? history.maxHpa : 1025
        let minP = safeMin - 1
        let maxP = safeMax + 1
        let span = max(maxP - minP, 1)
        let ruleColor = IOSTheme.hairline(scheme, contrast: contrast)
        let accentColor = IOSTheme.accent(scheme, contrast: contrast)
        let secondaryInk = IOSTheme.secondaryInk(scheme, contrast: contrast)
        let isRTL = layoutDirection == .rightToLeft
        let activePoint = validPoints.first(where: { $0.hourIndex == activeHour })
            ?? validPoints.min(by: { abs($0.hourIndex - activeHour) < abs($1.hourIndex - activeHour) })

        let titleString = store.selectedDayIndex == nil ? "48\u{00A0}h Barometric Pressure" : "Barometric Pressure"
        let chartTitle = Text(titleString)
            .font(.caption.weight(.medium))
            .foregroundStyle(secondaryInk)
        let trailingReadout: Text = {
            if isInspecting, let pt = activePoint {
                return Text("\(store.formatter.pressure(pt.medianHpa)) · \(store.timeLabels.dayTime(pt.time))".nonBreakingWeatherUnits)
                    .font(.caption.weight(.semibold))
                    .monospacedDigit()
                    .foregroundStyle(accentColor)
            }
            return Text("Net \(store.formatter.pressureDelta(history.netChangeHpa, includeUnit: true))".nonBreakingWeatherUnits)
                .font(.caption.weight(.medium))
                .monospacedDigit()
                .foregroundStyle(history.hasRapidDrop ? IOSTheme.warning(scheme, contrast: contrast) : secondaryInk)
        }()

        let accessibilitySummary: String = {
            var parts = [
                "48-hour barometric pressure chart, net change \(store.formatter.pressureDelta(history.netChangeHpa, includeUnit: true))",
            ]
            if let pt = activePoint {
                let timeDesc = isInspecting ? store.timeLabels.dayTime(pt.time) : "now"
                parts.append("At \(timeDesc), \(store.formatter.pressure(pt.medianHpa))")
            }
            return parts.joined(separator: ". ")
        }()

        return VStack(alignment: .leading, spacing: 6) {
            ViewThatFits(in: .horizontal) {
                HStack(spacing: 8) {
                    chartTitle.fixedSize(horizontal: true, vertical: false)
                    Spacer(minLength: 8)
                    trailingReadout.fixedSize(horizontal: true, vertical: false)
                }

                VStack(alignment: .leading, spacing: 2) {
                    chartTitle.fixedSize(horizontal: false, vertical: true)
                    trailingReadout.fixedSize(horizontal: false, vertical: true)
                }
            }

            Canvas { context, size in
                let pts = history.points
                let padX: CGFloat = 6
                let padY: CGFloat = 9
                let plotW = max(size.width - padX * 2, 1)
                let plotH = max(size.height - padY * 2, 1)
                guard size.width > 16, size.height > 18, !validPoints.isEmpty else { return }

                let minHour = validPoints.map(\.hourIndex).min() ?? 0
                let maxHour = validPoints.map(\.hourIndex).max() ?? minHour
                let hourSpan = max(maxHour - minHour, 1)

                func x(forHour hourIndex: Int) -> CGFloat {
                    if maxHour == minHour { return size.width / 2 }
                    let raw = CGFloat(hourIndex - minHour) / CGFloat(hourSpan)
                    let oriented = isRTL ? (1 - raw) : raw
                    return padX + oriented * plotW
                }
                func y(_ p: Double) -> CGFloat {
                    let norm = min(max((p - minP) / span, 0), 1)
                    return size.height - padY - CGFloat(norm) * plotH
                }

                // 1013.25 hPa standard reference line when in range
                if (minP...maxP).contains(1013.25) {
                    let ry = y(1013.25)
                    var ref = Path()
                    ref.move(to: CGPoint(x: padX, y: ry))
                    ref.addLine(to: CGPoint(x: size.width - padX, y: ry))
                    context.stroke(ref, with: .color(ruleColor), style: StrokeStyle(lineWidth: 0.7, dash: [3, 3]))
                }

                // Subtle multi-model pressure spread band (broken cleanly across missing hours)
                if history.hasEnvelopeSpread {
                    let bandColor = accentColor.opacity(scheme == .dark ? 0.16 : 0.11)
                    var upperRun: [CGPoint] = []
                    var lowerRun: [CGPoint] = []
                    var lastBandHour: Int?

                    func flushBand() {
                        defer {
                            upperRun.removeAll(keepingCapacity: true)
                            lowerRun.removeAll(keepingCapacity: true)
                        }
                        guard upperRun.count >= 2 else { return }
                        var band = Path()
                        band.move(to: upperRun[0])
                        for pt in upperRun.dropFirst() { band.addLine(to: pt) }
                        for pt in lowerRun.reversed() { band.addLine(to: pt) }
                        band.closeSubpath()
                        context.fill(band, with: .color(bandColor))
                    }

                    for pt in pts {
                        guard pt.minHpa.isFinite, pt.maxHpa.isFinite else {
                            flushBand()
                            lastBandHour = nil
                            continue
                        }
                        if let prev = lastBandHour, pt.hourIndex - prev > 1 {
                            flushBand()
                        }
                        let px = x(forHour: pt.hourIndex)
                        upperRun.append(CGPoint(x: px, y: y(pt.maxHpa)))
                        lowerRun.append(CGPoint(x: px, y: y(pt.minHpa)))
                        lastBandHour = pt.hourIndex
                    }
                    flushBand()
                }

                // Break curve cleanly across missing interior hours or non-finite values.
                var run: [CGPoint] = []
                var lastHour: Int?
                func flushRun() {
                    defer { run.removeAll(keepingCapacity: true) }
                    guard !run.isEmpty else { return }
                    if run.count == 1, let pt = run.first {
                        context.fill(
                            Path(ellipseIn: CGRect(x: pt.x - 2.5, y: pt.y - 2.5, width: 5, height: 5)),
                            with: .color(accentColor)
                        )
                        return
                    }
                    var curve = Path()
                    curve.move(to: run[0])
                    for pt in run.dropFirst() { curve.addLine(to: pt) }
                    context.stroke(curve, with: .color(accentColor), style: StrokeStyle(lineWidth: 2, lineCap: .round, lineJoin: .round))
                }

                for pt in pts {
                    guard pt.medianHpa.isFinite else {
                        flushRun()
                        lastHour = nil
                        continue
                    }
                    if let prev = lastHour, pt.hourIndex - prev > 1 {
                        flushRun()
                    }
                    run.append(CGPoint(x: x(forHour: pt.hourIndex), y: y(pt.medianHpa)))
                    lastHour = pt.hourIndex
                }
                flushRun()

                // Rapid pressure drop (storm front) markers
                if !history.frontMarkers.isEmpty {
                    let frontColor = IOSTheme.warning(scheme, contrast: contrast)
                    for marker in history.frontMarkers {
                        guard let markerPt = validPoints.first(where: { $0.hourIndex == marker.hourIndex }) else { continue }
                        let mx = x(forHour: marker.hourIndex)
                        let my = min(max(y(markerPt.medianHpa), 6), size.height - 6)
                        var frontLine = Path()
                        frontLine.move(to: CGPoint(x: mx, y: padY))
                        frontLine.addLine(to: CGPoint(x: mx, y: size.height - padY))
                        context.stroke(
                            frontLine,
                            with: .color(frontColor.opacity(contrast == .increased ? 0.90 : 0.65)),
                            style: StrokeStyle(lineWidth: 1.1, dash: [2.5, 2.5])
                        )
                        context.fill(
                            Path(ellipseIn: CGRect(x: mx - 4.25, y: my - 4.25, width: 8.5, height: 8.5)),
                            with: .color(IOSTheme.canvasHalo(scheme))
                        )
                        context.fill(
                            Path(ellipseIn: CGRect(x: mx - 2.75, y: my - 2.75, width: 5.5, height: 5.5)),
                            with: .color(frontColor)
                        )
                    }
                }

                // Active / scrubbed hour vertical hairline + haloed white active marker dot
                if isInspecting, let pt = activePoint {
                    let ax = x(forHour: pt.hourIndex)
                    let ay = min(max(y(pt.medianHpa), 8), size.height - 8)
                    var guide = Path()
                    guide.move(to: CGPoint(x: ax, y: max(padY - 5, 2)))
                    guide.addLine(to: CGPoint(x: ax, y: min(size.height - padY + 5, size.height - 2)))
                    context.stroke(
                        guide,
                        with: .color(accentColor.opacity(contrast == .increased ? 0.95 : 0.78)),
                        lineWidth: contrast == .increased ? 1.5 : 1.15
                    )

                    context.fill(
                        Path(ellipseIn: CGRect(x: ax - 7, y: ay - 7, width: 14, height: 14)),
                        with: .color(accentColor.opacity(scheme == .dark ? 0.30 : 0.22))
                    )
                    context.fill(
                        Path(ellipseIn: CGRect(x: ax - 5, y: ay - 5, width: 10, height: 10)),
                        with: .color(accentColor)
                    )
                    context.fill(
                        Path(ellipseIn: CGRect(x: ax - 3, y: ay - 3, width: 6, height: 6)),
                        with: .color(.white)
                    )
                } else if let firstPt = validPoints.first {
                    let ax = x(forHour: firstPt.hourIndex)
                    let ay = y(firstPt.medianHpa)
                    context.fill(
                        Path(ellipseIn: CGRect(x: ax - 4.5, y: ay - 4.5, width: 9, height: 9)),
                        with: .color(IOSTheme.canvasHalo(scheme))
                    )
                    context.fill(
                        Path(ellipseIn: CGRect(x: ax - 2.75, y: ay - 2.75, width: 5.5, height: 5.5)),
                        with: .color(accentColor)
                    )
                }
            }
            .environment(\.layoutDirection, .leftToRight)
            .frame(height: 68)
            .contentShape(Rectangle())
            .measureWidth($pressureChartWidth)
            .simultaneousGesture(
                DragGesture(minimumDistance: 4)
                    .onChanged { value in
                        let dx = abs(value.translation.width)
                        let dy = abs(value.translation.height)
                        if pressureScrubAxis == nil, max(dx, dy) >= 4 {
                            pressureScrubAxis = dx >= dy ? .horizontal : .vertical
                            if pressureScrubAxis == .horizontal {
                                selectionFeedback.prepare()
                            }
                        }
                        if pressureScrubAxis == .horizontal {
                            updatePressureScrub(
                                x: value.location.x,
                                width: pressureChartWidth > 0 ? pressureChartWidth : max(containerWidth - 24, 1),
                                points: validPoints,
                                isRTL: isRTL,
                                toggleIfSame: false
                            )
                        }
                    }
                    .onEnded { _ in
                        if pressureScrubAxis == .horizontal {
                            lastPressureDragEnd = Date()
                        }
                        pressureScrubAxis = nil
                    }
            )
            .simultaneousGesture(
                SpatialTapGesture(count: 1)
                    .onEnded { value in
                        guard pressureScrubAxis != .horizontal,
                              Date().timeIntervalSince(lastPressureDragEnd) >= 0.15 else { return }
                        updatePressureScrub(
                            x: value.location.x,
                            width: pressureChartWidth > 0 ? pressureChartWidth : max(containerWidth - 24, 1),
                            points: validPoints,
                            isRTL: isRTL,
                            toggleIfSame: true
                        )
                    }
            )
            .onDisappear {
                pressureScrubAxis = nil
            }
            .accessibilityElement(children: .ignore)
            .accessibilityLabel(accessibilitySummary)
            .accessibilityHint("Swipe up or down to scrub pressure hours across the forecast.")
            .accessibilityAdjustableAction { direction in
                guard validPoints.count > 1 else { return }
                let currentIdx: Int = {
                    if let current = scrubber.scrubbedHour,
                       let match = validPoints.firstIndex(where: { $0.hourIndex == current }) {
                        return match
                    }
                    return 0
                }()
                switch direction {
                case .increment:
                    let next = min(currentIdx + 1, validPoints.count - 1)
                    let targetHour = validPoints[next].hourIndex
                    if scrubber.scrubbedHour != targetHour {
                        scrubber.scrubbedHour = targetHour
                        selectionFeedback.selectionChanged()
                    }
                case .decrement:
                    let prev = max(currentIdx - 1, 0)
                    let targetHour: Int? = prev == 0 ? nil : validPoints[prev].hourIndex
                    if scrubber.scrubbedHour != targetHour {
                        scrubber.scrubbedHour = targetHour
                        selectionFeedback.selectionChanged()
                    }
                @unknown default:
                    break
                }
            }

            let startTick = store.selectedDayIndex == nil
                ? "Now"
                : (validPoints.first.map { store.timeLabels.hour($0.time) } ?? "Start")
            let endTick = store.selectedDayIndex == nil
                ? "+48\u{00A0}h"
                : (validPoints.last.map { store.timeLabels.hour($0.time) } ?? "End")
            let rangeText = "\(store.formatter.pressure(safeMin))–\(store.formatter.pressure(safeMax))".nonBreakingWeatherUnits
            HStack(spacing: 8) {
                Text(startTick)
                    .fixedSize(horizontal: true, vertical: false)
                Spacer(minLength: 4)
                Text(rangeText)
                    .lineLimit(1)
                    .minimumScaleFactor(0.85)
                Spacer(minLength: 4)
                Text(endTick)
                    .fixedSize(horizontal: true, vertical: false)
            }
            .font(.caption2)
            .monospacedDigit()
            .foregroundStyle(secondaryInk)
            .accessibilityHidden(true)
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

    private func updatePressureScrub(
        x: CGFloat,
        width: CGFloat,
        points: [PressureHistoryPoint],
        isRTL: Bool,
        toggleIfSame: Bool
    ) {
        guard !points.isEmpty, width > 12 else { return }
        let padX: CGFloat = 6
        let plotW = max(width - padX * 2, 1)
        let rawFrac = min(max(Double((x - padX) / plotW), 0), 1)
        let frac = isRTL ? (1 - rawFrac) : rawFrac

        let minHour = points.map(\.hourIndex).min() ?? 0
        let maxHour = points.map(\.hourIndex).max() ?? minHour
        let targetHour = Double(minHour) + frac * Double(max(maxHour - minHour, 0))

        guard let nearest = points.min(by: {
            abs(Double($0.hourIndex) - targetHour) < abs(Double($1.hourIndex) - targetHour)
        }) else { return }

        if toggleIfSame && scrubber.scrubbedHour == nearest.hourIndex {
            scrubber.scrubbedHour = nil
            selectionFeedback.selectionChanged()
        } else if scrubber.scrubbedHour != nearest.hourIndex {
            scrubber.scrubbedHour = nearest.hourIndex
            selectionFeedback.selectionChanged()
            selectionFeedback.prepare()
        }
    }

    // MARK: - Daylight Solar Arc & Moon Phase

    private func solarAndMoonSection(
        _ solar: SolarDay,
        moon: MoonPhase,
        elevationCurve: [Double],
        comparison: Comparison?,
        hourCount: Int,
        isInspecting: Bool,
        hourDate: Date?,
        showResetChip: Bool
    ) -> some View {
        let isRTL = layoutDirection == .rightToLeft
        let secondaryInk = IOSTheme.secondaryInk(scheme, contrast: contrast)
        let titleView = Text("Daylight & Moon")
            .font(.footnote.weight(.semibold))
            .foregroundStyle(secondaryInk)
            .textCase(.uppercase)
            .tracking(0.5)
            .accessibilityAddTraits(.isHeader)

        let statusText: String? = {
            if solar.isPolarDay { return "24\u{00A0}h daylight" }
            if solar.isPolarNight { return "Polar night" }
            if solar.isDaylight {
                return "\(UnitFormatter.duration(minutes: solar.remainingDaylightMinutes)) left"
            }
            if let until = solar.minutesUntilSunrise {
                return "Sunrise in \(UnitFormatter.duration(minutes: until))"
            }
            return isInspecting ? "After sunset" : nil
        }()

        let trailingStatusView: AnyView = {
            if isInspecting, let hourDate {
                if showResetChip {
                    return AnyView(scrubbedTimestampChip(hourDate))
                }
                // Calm, borderless inline tabular timestamp when ATMOSPHERE already owns
                // the single 44pt reset pill above (zero duplicated pill noise).
                return AnyView(
                    Text(store.timeLabels.dayTime(hourDate).nonBreakingWeatherUnits)
                        .font(.caption.weight(.medium))
                        .monospacedDigit()
                        .foregroundStyle(secondaryInk)
                        .accessibilityLabel("Inspecting \(store.timeLabels.dayTime(hourDate))")
                )
            } else if let statusText {
                return AnyView(
                    Text(statusText)
                        .font(.caption.weight(.medium))
                        .monospacedDigit()
                        .foregroundStyle(secondaryInk)
                )
            }
            return AnyView(EmptyView())
        }()

        let sunTimes = HStack(spacing: 16) {
            if let sunrise = solar.sunrise {
                Label(store.timeLabels.time(sunrise).nonBreakingWeatherUnits, systemImage: "sunrise.fill")
                    .font(.footnote.weight(.medium))
                    .monospacedDigit()
                    .foregroundStyle(.primary)
                    .accessibilityLabel("Sunrise \(store.timeLabels.time(sunrise))")
            }
            if let sunset = solar.sunset {
                Label(store.timeLabels.time(sunset).nonBreakingWeatherUnits, systemImage: "sunset.fill")
                    .font(.footnote.weight(.medium))
                    .monospacedDigit()
                    .foregroundStyle(.primary)
                    .accessibilityLabel("Sunset \(store.timeLabels.time(sunset))")
            }
        }

        let moonBadge = HStack(alignment: .firstTextBaseline, spacing: 5) {
            Image(systemName: moonSymbol(moon.kind))
                .font(.caption)
                .foregroundStyle(secondaryInk)
                .accessibilityHidden(true)
            Text("\(moon.kind.label) · \(moon.illuminationPct)%")
                .font(.caption)
                .monospacedDigit()
                .foregroundStyle(secondaryInk)
                .fixedSize(horizontal: false, vertical: true)
        }
        .accessibilityElement(children: .ignore)
        .accessibilityLabel("\(moon.kind.label), \(moon.illuminationPct) percent illuminated")

        let beforeNoon = solar.solarNoon.map { solar.reference < $0 } ?? false
        let goldenRange = beforeNoon
            ? (solar.morningGoldenRange ?? solar.eveningGoldenRange)
            : (solar.eveningGoldenRange ?? solar.morningGoldenRange)

        return VStack(alignment: .leading, spacing: 8) {
            ViewThatFits(in: .horizontal) {
                HStack(spacing: 8) {
                    titleView
                        .fixedSize(horizontal: true, vertical: false)
                    Spacer(minLength: 8)
                    trailingStatusView
                        .fixedSize(horizontal: true, vertical: false)
                }
                .frame(minHeight: ((isInspecting && showResetChip) || useWideSecondarySplit) ? 44 : 24)

                VStack(alignment: .leading, spacing: 4) {
                    titleView
                    trailingStatusView
                }
            }

            solarArcCanvas(
                solar,
                elevationCurve: elevationCurve,
                isInspecting: isInspecting,
                isRTL: isRTL
            )
            .frame(height: 68)
            .contentShape(Rectangle())
            .measureWidth($solarArcWidth)
            .simultaneousGesture(
                DragGesture(minimumDistance: 4)
                    .onChanged { value in
                        guard let comparison else { return }
                        let dx = abs(value.translation.width)
                        let dy = abs(value.translation.height)
                        if solarScrubAxis == nil, max(dx, dy) >= 4 {
                            solarScrubAxis = dx >= dy ? .horizontal : .vertical
                            if solarScrubAxis == .horizontal {
                                solarDragAnchor = (solar.dayStart, solar.dayEnd)
                                selectionFeedback.prepare()
                            }
                        }
                        if solarScrubAxis == .horizontal {
                            let anchor = solarDragAnchor ?? (solar.dayStart, solar.dayEnd)
                            updateSolarScrub(
                                x: value.location.x,
                                width: solarArcWidth > 0 ? solarArcWidth : max(containerWidth, 1),
                                dayStart: anchor.dayStart,
                                dayEnd: anchor.dayEnd,
                                comparison: comparison,
                                isRTL: isRTL,
                                toggleIfSame: false
                            )
                        }
                    }
                    .onEnded { _ in
                        if solarScrubAxis == .horizontal {
                            lastSolarDragEnd = Date()
                        }
                        solarScrubAxis = nil
                        solarDragAnchor = nil
                    }
            )
            .simultaneousGesture(
                SpatialTapGesture(count: 1)
                    .onEnded { value in
                        guard let comparison,
                              solarScrubAxis != .horizontal,
                              Date().timeIntervalSince(lastSolarDragEnd) >= 0.15 else { return }
                        updateSolarScrub(
                            x: value.location.x,
                            width: solarArcWidth > 0 ? solarArcWidth : max(containerWidth, 1),
                            dayStart: solar.dayStart,
                            dayEnd: solar.dayEnd,
                            comparison: comparison,
                            isRTL: isRTL,
                            toggleIfSame: true
                        )
                    }
            )
            .onDisappear {
                solarScrubAxis = nil
                solarDragAnchor = nil
            }
            .accessibilityElement(children: .ignore)
            .accessibilityLabel(solarAccessibilityLabel(solar, isInspecting: isInspecting, hourDate: hourDate))
            .accessibilityHint("Swipe up or down to scrub solar hours across the forecast.")
            .accessibilityAdjustableAction { direction in
                guard hourCount > 1 else { return }
                let current = scrubber.scrubbedHour ?? 0
                switch direction {
                case .increment:
                    let next = min(current + 1, hourCount - 1)
                    if scrubber.scrubbedHour != next {
                        scrubber.scrubbedHour = next
                        selectionFeedback.selectionChanged()
                    }
                case .decrement:
                    let prev = max(current - 1, 0)
                    let target: Int? = prev == 0 ? nil : prev
                    if scrubber.scrubbedHour != target {
                        scrubber.scrubbedHour = target
                        selectionFeedback.selectionChanged()
                    }
                @unknown default:
                    break
                }
            }

            ViewThatFits(in: .horizontal) {
                HStack(spacing: 12) {
                    sunTimes
                        .fixedSize(horizontal: true, vertical: false)
                    Spacer(minLength: 8)
                    moonBadge
                        .fixedSize(horizontal: true, vertical: false)
                }

                VStack(alignment: .leading, spacing: 6) {
                    ViewThatFits(in: .horizontal) {
                        sunTimes
                            .fixedSize(horizontal: true, vertical: false)
                        VStack(alignment: .leading, spacing: 4) {
                            if let sunrise = solar.sunrise {
                                Label(store.timeLabels.time(sunrise).nonBreakingWeatherUnits, systemImage: "sunrise.fill")
                                    .font(.footnote.weight(.medium))
                                    .monospacedDigit()
                                    .foregroundStyle(.primary)
                            }
                            if let sunset = solar.sunset {
                                Label(store.timeLabels.time(sunset).nonBreakingWeatherUnits, systemImage: "sunset.fill")
                                    .font(.footnote.weight(.medium))
                                    .monospacedDigit()
                                    .foregroundStyle(.primary)
                            }
                        }
                    }
                    moonBadge
                }
            }

            let footerParts: [String] = {
                var parts: [String] = []
                if isInspecting, let statusText {
                    parts.append(statusText)
                }
                if let golden = goldenRange {
                    parts.append("Golden hour \(store.timeLabels.range(from: golden.start, to: golden.end))".nonBreakingWeatherUnits)
                }
                return parts
            }()
            if !footerParts.isEmpty {
                Text(footerParts.joined(separator: " · "))
                    .font(.caption.weight(solar.activeLightPhase == .goldenHour ? .semibold : .regular))
                    .foregroundStyle(solar.activeLightPhase == .goldenHour ? Color.primary : secondaryInk)
                    .monospacedDigit()
                    .fixedSize(horizontal: false, vertical: true)
            }
        }
    }

    private func updateSolarScrub(
        x: CGFloat,
        width: CGFloat,
        dayStart: Date,
        dayEnd: Date,
        comparison: Comparison,
        isRTL: Bool,
        toggleIfSame: Bool
    ) {
        let hourCount = min(comparison.grid.size, comparison.consensus.count)
        guard hourCount > 0, width > 12 else { return }
        let padX: CGFloat = 6
        let plotW = max(width - padX * 2, 1)
        let rawFrac = min(max(Double((x - padX) / plotW), 0), 1)
        let frac = isRTL ? (1 - rawFrac) : rawFrac

        guard let targetIdx = Self.hourIndexForSolarFraction(
            frac,
            dayStart: dayStart,
            dayEnd: dayEnd,
            grid: comparison.grid,
            maxCount: hourCount
        ) else { return }

        if toggleIfSame && scrubber.scrubbedHour == targetIdx {
            scrubber.scrubbedHour = nil
            selectionFeedback.selectionChanged()
        } else if scrubber.scrubbedHour != targetIdx {
            scrubber.scrubbedHour = targetIdx
            selectionFeedback.selectionChanged()
            selectionFeedback.prepare()
        }
    }

    /// Maps a normalized `[0, 1]` horizontal fraction across `[dayStart .. dayEnd]` to the nearest valid
    /// hour index in `grid`, preferring hours strictly within `[dayStart, dayEnd)` when available so
    /// scrubbing to the trailing edge never wraps into the next calendar day and jumps the arc.
    private static func hourIndexForSolarFraction(
        _ fraction: Double,
        dayStart: Date,
        dayEnd: Date,
        grid: TimeGrid,
        maxCount: Int
    ) -> Int? {
        let count = min(grid.size, maxCount)
        guard count > 0, fraction.isFinite else { return nil }
        let clamped = min(max(fraction, 0), 1)
        let span = max(dayEnd.timeIntervalSince(dayStart), 0)
        let target = dayStart.addingTimeInterval(clamped * span)

        var bestSameDayIndex: Int?
        var bestSameDayDelta = TimeInterval.infinity
        var bestAnyIndex = 0
        var bestAnyDelta = TimeInterval.infinity

        for idx in 0..<count {
            let t = grid.time(at: idx)
            let delta = abs(t.timeIntervalSince(target))
            if delta < bestAnyDelta {
                bestAnyDelta = delta
                bestAnyIndex = idx
            }
            if t >= dayStart && t < dayEnd, delta < bestSameDayDelta {
                bestSameDayDelta = delta
                bestSameDayIndex = idx
            }
        }
        return bestSameDayIndex ?? bestAnyIndex
    }

    private func solarAccessibilityLabel(
        _ solar: SolarDay,
        isInspecting: Bool,
        hourDate: Date?
    ) -> String {
        var parts = ["Solar daylight progress"]
        if isInspecting, let hourDate {
            parts.append("inspecting \(store.timeLabels.dayTime(hourDate))")
        }
        if solar.isPolarDay {
            parts.append("24 hours of daylight")
        } else if solar.isPolarNight {
            parts.append("polar night")
        } else if solar.isDaylight {
            parts.append("\(UnitFormatter.duration(minutes: solar.remainingDaylightMinutes)) of daylight remaining")
        } else if let until = solar.minutesUntilSunrise {
            parts.append("sunrise in \(UnitFormatter.duration(minutes: until))")
        } else {
            parts.append("after sunset")
        }
        if let sunrise = solar.sunrise {
            parts.append("sunrise at \(store.timeLabels.time(sunrise))")
        }
        if let sunset = solar.sunset {
            parts.append("sunset at \(store.timeLabels.time(sunset))")
        }
        return parts.joined(separator: ", ")
    }

    private func solarArcCanvas(
        _ solar: SolarDay,
        elevationCurve: [Double],
        isInspecting: Bool,
        isRTL: Bool
    ) -> some View {
        let horizonColor = IOSTheme.hairline(scheme, contrast: contrast)
        let sunColor = Color(hex: scheme == .dark ? 0xF5BE41 : 0xD9820B)
        let nightArcColor: Color = {
            if contrast == .increased {
                return scheme == .dark ? Color.white.opacity(0.46) : Color.black.opacity(0.42)
            }
            return Color.secondary.opacity(scheme == .dark ? 0.34 : 0.28)
        }()
        let accentColor = IOSTheme.accent(scheme, contrast: contrast)
        let secondaryInk = IOSTheme.secondaryInk(scheme, contrast: contrast)
        let guideColor = accentColor.opacity(contrast == .increased ? 0.95 : 0.78)
        let guideWidth: CGFloat = contrast == .increased ? 1.5 : 1.15
        let horizonWidth: CGFloat = contrast == .increased ? 1.1 : 0.75

        return Canvas { context, size in
            guard size.width > 16, size.height > 18 else { return }
            let padX: CGFloat = 6
            let padTop: CGFloat = 8
            let padBottom: CGFloat = 8
            let plotW = max(size.width - padX * 2, 1)
            let plotH = max(size.height - padTop - padBottom, 1)

            func xFor(_ frac: Double) -> CGFloat {
                let clamped = CGFloat(min(max(frac.isFinite ? frac : 0.5, 0), 1))
                let oriented = isRTL ? (1 - clamped) : clamped
                return padX + plotW * oriented
            }

            if elevationCurve.count >= 2 {
                let minElev = min(elevationCurve.min() ?? -12, -12)
                let maxElev = max(elevationCurve.max() ?? 12, 12)
                let horizonFrac: CGFloat = solar.isPolarDay ? 0.84 : (solar.isPolarNight ? 0.22 : 0.60)
                let horizonY = padTop + plotH * horizonFrac
                let aboveSpan = max(maxElev - Solar.daylightHorizonDegrees, 8)
                let belowSpan = max(Solar.daylightHorizonDegrees - minElev, 8)

                func yFor(_ elev: Double) -> CGFloat {
                    let safeElev = elev.isFinite ? elev : 0
                    if safeElev >= Solar.daylightHorizonDegrees {
                        let t = CGFloat(min(max((safeElev - Solar.daylightHorizonDegrees) / aboveSpan, 0), 1))
                        return horizonY - (horizonY - padTop) * t
                    } else {
                        let t = CGFloat(min(max((Solar.daylightHorizonDegrees - safeElev) / belowSpan, 0), 1))
                        return horizonY + (padTop + plotH - horizonY) * t
                    }
                }

                // Horizon hairline
                var horizon = Path()
                horizon.move(to: CGPoint(x: padX, y: horizonY))
                horizon.addLine(to: CGPoint(x: size.width - padX, y: horizonY))
                context.stroke(horizon, with: .color(horizonColor), lineWidth: horizonWidth)

                // Daylight area fill + Day/Night arc curves
                var dayArc = Path()
                var dayFill = Path()
                var nightArc = Path()
                var inDay = false
                var inNight = false
                var dayStartX: CGFloat = 0
                var lastDayX: CGFloat = 0
                let denom = Double(elevationCurve.count - 1)

                for (i, elev) in elevationCurve.enumerated() {
                    let x = xFor(Double(i) / denom)
                    let y = yFor(elev)
                    if elev >= Solar.daylightHorizonDegrees {
                        if !inDay {
                            dayArc.move(to: CGPoint(x: x, y: y))
                            dayFill.move(to: CGPoint(x: x, y: horizonY))
                            dayFill.addLine(to: CGPoint(x: x, y: y))
                            dayStartX = x
                            inDay = true
                        } else {
                            dayArc.addLine(to: CGPoint(x: x, y: y))
                            dayFill.addLine(to: CGPoint(x: x, y: y))
                        }
                        lastDayX = x
                        inNight = false
                    } else {
                        if inDay {
                            dayFill.addLine(to: CGPoint(x: x, y: horizonY))
                            dayFill.addLine(to: CGPoint(x: dayStartX, y: horizonY))
                            dayFill.closeSubpath()
                            inDay = false
                        }
                        if !inNight {
                            nightArc.move(to: CGPoint(x: x, y: y))
                            inNight = true
                        } else {
                            nightArc.addLine(to: CGPoint(x: x, y: y))
                        }
                    }
                }
                if inDay {
                    dayFill.addLine(to: CGPoint(x: lastDayX, y: horizonY))
                    dayFill.addLine(to: CGPoint(x: dayStartX, y: horizonY))
                    dayFill.closeSubpath()
                }

                if !solar.isPolarNight {
                    context.fill(
                        dayFill,
                        with: .linearGradient(
                            Gradient(colors: [
                                sunColor.opacity(scheme == .dark ? 0.22 : 0.16),
                                sunColor.opacity(0.01),
                            ]),
                            startPoint: CGPoint(x: 0, y: padTop),
                            endPoint: CGPoint(x: 0, y: horizonY)
                        )
                    )
                }

                context.stroke(nightArc, with: .color(nightArcColor), style: StrokeStyle(lineWidth: 1.5, lineCap: .round))
                context.stroke(dayArc, with: .color(sunColor.opacity(0.84)), style: StrokeStyle(lineWidth: 2, lineCap: .round, lineJoin: .round))

                // Sunrise & sunset ticks on horizon
                let daySpan = max(solar.dayEnd.timeIntervalSince(solar.dayStart), 1)
                for event in [solar.sunrise, solar.sunset].compactMap({ $0 }) {
                    let ex = xFor(event.timeIntervalSince(solar.dayStart) / daySpan)
                    var tick = Path()
                    tick.move(to: CGPoint(x: ex, y: horizonY - 2.5))
                    tick.addLine(to: CGPoint(x: ex, y: horizonY + 2.5))
                    context.stroke(tick, with: .color(sunColor), style: StrokeStyle(lineWidth: 1.4, lineCap: .round))
                }

                // Active / scrubbed sun position
                let sx = xFor(solar.dayFraction)
                let sy = min(max(yFor(solar.currentElevation), 7), size.height - 7)

                if isInspecting {
                    var guide = Path()
                    guide.move(to: CGPoint(x: sx, y: max(padTop - 4, 2)))
                    guide.addLine(to: CGPoint(x: sx, y: min(size.height - padBottom + 4, size.height - 2)))
                    context.stroke(guide, with: .color(guideColor), lineWidth: guideWidth)
                }

                let activeDotColor: Color = solar.isDaylight
                    ? sunColor
                    : (isInspecting ? accentColor : secondaryInk)
                if solar.isDaylight || isInspecting {
                    context.fill(
                        Path(ellipseIn: CGRect(x: sx - 8, y: sy - 8, width: 16, height: 16)),
                        with: .color(activeDotColor.opacity(scheme == .dark ? 0.28 : 0.22))
                    )
                }
                context.fill(
                    Path(ellipseIn: CGRect(x: sx - 5.5, y: sy - 5.5, width: 11, height: 11)),
                    with: .color(IOSTheme.canvasHalo(scheme))
                )
                context.fill(
                    Path(ellipseIn: CGRect(x: sx - 4, y: sy - 4, width: 8, height: 8)),
                    with: .color(activeDotColor)
                )
            } else {
                // Fallback cosine curve if elevation curve is unavailable
                let horizonY = size.height * 0.56
                let amplitude = size.height * 0.34
                var horizon = Path()
                horizon.move(to: CGPoint(x: padX, y: horizonY))
                horizon.addLine(to: CGPoint(x: size.width - padX, y: horizonY))
                context.stroke(horizon, with: .color(horizonColor), lineWidth: horizonWidth)

                let steps = 72
                var dayArc = Path()
                var nightArc = Path()
                var prevPoint: CGPoint?
                var prevAbove = false
                for i in 0...steps {
                    let frac = Double(i) / Double(steps)
                    let x = xFor(frac)
                    let angle = (frac - 0.5) * 2.0 * .pi
                    let y = horizonY - CGFloat(cos(angle)) * amplitude
                    let pt = CGPoint(x: x, y: y)
                    let isAbove = y <= horizonY
                    if let prev = prevPoint {
                        if isAbove || prevAbove {
                            dayArc.move(to: prev)
                            dayArc.addLine(to: pt)
                        } else {
                            nightArc.move(to: prev)
                            nightArc.addLine(to: pt)
                        }
                    }
                    prevPoint = pt
                    prevAbove = isAbove
                }
                context.stroke(nightArc, with: .color(nightArcColor), style: StrokeStyle(lineWidth: 1.6, lineCap: .round))
                context.stroke(dayArc, with: .color(sunColor.opacity(0.78)), style: StrokeStyle(lineWidth: 2, lineCap: .round))

                let nowFrac = solar.dayFraction.isFinite ? min(max(solar.dayFraction, 0), 1) : 0.5
                let sx = xFor(nowFrac)
                let sAngle = (nowFrac - 0.5) * 2.0 * .pi
                let sy = min(max(horizonY - CGFloat(cos(sAngle)) * amplitude, 7), size.height - 7)
                if isInspecting {
                    var guide = Path()
                    guide.move(to: CGPoint(x: sx, y: 2))
                    guide.addLine(to: CGPoint(x: sx, y: size.height - 2))
                    context.stroke(guide, with: .color(guideColor), lineWidth: guideWidth)
                }
                let activeDotColor: Color = solar.isDaylight
                    ? sunColor
                    : (isInspecting ? accentColor : secondaryInk)
                context.fill(Path(ellipseIn: CGRect(x: sx - 5.5, y: sy - 5.5, width: 11, height: 11)), with: .color(IOSTheme.canvasHalo(scheme)))
                context.fill(Path(ellipseIn: CGRect(x: sx - 4, y: sy - 4, width: 8, height: 8)), with: .color(activeDotColor))
            }
        }
        .environment(\.layoutDirection, .leftToRight)
    }

    private func moonSymbol(_ kind: MoonPhaseKind) -> String {
        switch kind {
        case .newMoon: return "moonphase.new.moon"
        case .waxingCrescent: return "moonphase.waxing.crescent"
        case .firstQuarter: return "moonphase.first.quarter"
        case .waxingGibbous: return "moonphase.waxing.gibbous"
        case .fullMoon: return "moonphase.full.moon"
        case .waningGibbous: return "moonphase.waning.gibbous"
        case .lastQuarter: return "moonphase.last.quarter"
        case .waningCrescent: return "moonphase.waning.crescent"
        }
    }

    // MARK: - Air Quality & Pollen

    private func airQualitySection(_ point: AirQualityPoint) -> some View {
        let scale = point.resolvedScale(preferring: store.aqiScale)
        let aqi = point.aqiValue(for: scale)
        let pollen = point.pollenSummary
        let secondaryInk = IOSTheme.secondaryInk(scheme, contrast: contrast)

        let titleView = Text("Air Quality")
            .font(.footnote.weight(.semibold))
            .foregroundStyle(secondaryInk)
            .textCase(.uppercase)
            .tracking(0.5)
            .accessibilityAddTraits(.isHeader)
        let scaleToggle = Group {
            if point.hasBothAQIScales {
                IOSSegmentedBar(items: AQIScale.allCases, selection: $store.aqiScale, compact: true) { $0.shortLabel }
            } else if aqi != nil {
                Text(scale.shortLabel)
                    .font(.caption.weight(.semibold))
                    .foregroundStyle(secondaryInk)
                    .padding(.horizontal, 8)
                    .padding(.vertical, 4)
                    .background(Capsule().fill(IOSTheme.subtleFill(scheme, contrast: contrast)))
                    .overlay(
                        Capsule().strokeBorder(
                            contrast == .increased ? IOSTheme.controlBorder(scheme, contrast: contrast) : Color.clear,
                            lineWidth: 0.75
                        )
                    )
            }
        }

        let aqiBadge = Group {
            if let aqi {
                let badgeColor = IOSTheme.aqiColor(aqi, scale: scale, scheme: scheme)
                let numberText = Text("\(aqi)")
                    .font(.title2.weight(.semibold))
                    .monospacedDigit()
                    .foregroundStyle(badgeColor)
                let categoryText = Text(AirQualityMetrics.categoryLabel(aqi: aqi, scale: scale))
                    .font(.subheadline.weight(.medium))
                    .foregroundStyle(.primary)
                    .fixedSize(horizontal: false, vertical: true)

                ViewThatFits(in: .horizontal) {
                    HStack(alignment: .firstTextBaseline, spacing: 6) {
                        numberText.fixedSize(horizontal: true, vertical: false)
                        categoryText.fixedSize(horizontal: true, vertical: false)
                    }

                    VStack(alignment: .leading, spacing: 2) {
                        numberText
                        categoryText
                    }
                }
                .accessibilityElement(children: .combine)
            }
        }

        let pollenText = Group {
            if pollen.isAvailable, let dominant = pollen.dominantType {
                Text("\(dominant) pollen · \(pollen.level.label)")
                    .font(.caption.weight(.medium))
                    .foregroundStyle(secondaryInk)
                    .fixedSize(horizontal: false, vertical: true)
            }
        }

        return VStack(alignment: .leading, spacing: 10) {
            if dynamicTypeSize.isAccessibilitySize {
                VStack(alignment: .leading, spacing: 8) {
                    titleView
                    scaleToggle
                }
                VStack(alignment: .leading, spacing: 4) {
                    aqiBadge
                    pollenText
                }
            } else {
                ViewThatFits(in: .horizontal) {
                    HStack(spacing: 8) {
                        titleView
                            .fixedSize(horizontal: true, vertical: false)
                        Spacer(minLength: 8)
                        scaleToggle
                            .fixedSize(horizontal: true, vertical: false)
                    }
                    .frame(minHeight: 36)

                    VStack(alignment: .leading, spacing: 8) {
                        titleView
                        scaleToggle
                    }
                }

                ViewThatFits(in: .horizontal) {
                    HStack(spacing: 14) {
                        aqiBadge
                            .fixedSize(horizontal: true, vertical: false)
                        Spacer(minLength: 8)
                        pollenText
                            .fixedSize(horizontal: true, vertical: false)
                    }

                    VStack(alignment: .leading, spacing: 4) {
                        aqiBadge
                        pollenText
                    }
                }
            }

            let aqColumns: [GridItem] = {
                if dynamicTypeSize.isAccessibilitySize {
                    return Array(repeating: GridItem(.flexible(), spacing: 12, alignment: .leading), count: containerWidth >= 640 ? 2 : 1)
                }
                return [GridItem(.adaptive(minimum: dynamicTypeSize >= .xxLarge ? 120 : 95), spacing: 12)]
            }()

            LazyVGrid(
                columns: aqColumns,
                alignment: .leading,
                spacing: 10
            ) {
                if let pm25 = point.pm25, pm25.isFinite {
                    aqPill(label: "PM2.5", value: "\(UnitFormatter.fixed(pm25, 1))\u{00A0}µg/m³")
                }
                if let pm10 = point.pm10, pm10.isFinite {
                    aqPill(label: "PM10", value: "\(UnitFormatter.fixed(pm10, 1))\u{00A0}µg/m³")
                }
                if let o3 = point.ozone, o3.isFinite {
                    aqPill(label: "O₃", value: "\(Int(o3.rounded()))\u{00A0}µg/m³")
                }
            }
        }
    }

    private func aqPill(label: String, value: String) -> some View {
        VStack(alignment: .leading, spacing: 1) {
            Text(label)
                .font(.caption2.weight(.medium))
                .foregroundStyle(IOSTheme.secondaryInk(scheme, contrast: contrast))
            Text(value)
                .font(.footnote.weight(.medium))
                .monospacedDigit()
        }
        .accessibilityElement(children: .combine)
    }
}
