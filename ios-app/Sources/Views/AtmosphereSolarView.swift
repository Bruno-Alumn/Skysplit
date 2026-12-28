// SPDX-License-Identifier: LGPL-3.0-only
import SwiftUI

/// Atmosphere metrics, 48-hour barometric pressure trend, Daylight solar arc, Moon phase, and Air Quality & Pollen.
struct AtmosphereSolarView: View {
    @ObservedObject var store: IOSWeatherStore

    @Environment(\.colorScheme) private var scheme
    @Environment(\.colorSchemeContrast) private var contrast
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize
    @State private var showPressureChart = false
    @State private var containerWidth: CGFloat = 0

    private var currentConsensus: Consensus? {
        store.comparison?.consensus.first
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
        VStack(alignment: .leading, spacing: IOSTheme.sectionSpacing) {
            if let consensus = currentConsensus {
                atmosphereSection(consensus)
            }
            if useWideSecondarySplit, let solar = store.solar, store.showAirQuality, let aq = store.currentAirQualityPoint {
                HairlineDivider()
                HStack(alignment: .top, spacing: 28) {
                    solarAndMoonSection(solar)
                        .frame(maxWidth: .infinity, alignment: .leading)
                    airQualitySection(aq)
                        .frame(maxWidth: .infinity, alignment: .leading)
                }
            } else {
                if let solar = store.solar {
                    HairlineDivider()
                    solarAndMoonSection(solar)
                        .id("solar")
                }
                if store.showAirQuality, let aq = store.currentAirQualityPoint {
                    HairlineDivider()
                    airQualitySection(aq)
                        .id("air-quality")
                }
            }
        }
        .measureWidth($containerWidth)
    }

    // MARK: - Atmosphere Metrics + 48h Pressure Chart

    private func atmosphereSection(_ c: Consensus) -> some View {
        let cols = Array(repeating: GridItem(.flexible(), spacing: 12, alignment: .topLeading), count: gridColumnCount)
        return VStack(alignment: .leading, spacing: 12) {
            Text("Atmosphere")
                .font(.footnote.weight(.semibold))
                .foregroundStyle(.secondary)
                .textCase(.uppercase)
                .tracking(0.5)
                .accessibilityAddTraits(.isHeader)

            let hasPressureHistory = (store.pressureHistory48h?.points.count ?? 0) >= 2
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
                    value: c.envelopes[.wind].flatMap { $0.median.isFinite ? store.formatter.detailed($0.median, metric: .wind) : nil } ?? "—",
                    subtitle: windSubtitle(c)
                )
                metricTile(
                    title: "Cloud cover",
                    value: c.envelopes[.clouds].flatMap { $0.median.isFinite ? "\(Int($0.median.rounded()))%" : nil } ?? "—",
                    subtitle: nil
                )
                Button {
                    guard hasPressureHistory else { return }
                    withAnimation(.easeOut(duration: 0.18)) {
                        showPressureChart.toggle()
                    }
                } label: {
                    VStack(alignment: .leading, spacing: 2) {
                        let pressureTitle = Text("Pressure")
                            .font(.caption.weight(.medium))
                            .foregroundStyle(.secondary)
                            .lineLimit(1)
                        let pressureAction = Group {
                            if hasPressureHistory {
                                HStack(spacing: 2) {
                                    Text(showPressureChart ? "Hide" : "48h")
                                        .font(.caption2.weight(.semibold))
                                        .monospacedDigit()
                                    Image(systemName: showPressureChart ? "chevron.up" : "chevron.down")
                                        .font(.caption2.weight(.bold))
                                        .imageScale(.small)
                                        .accessibilityHidden(true)
                                }
                                .foregroundStyle(IOSTheme.accent(scheme))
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

                        Text(c.surfacePressure.flatMap { $0.isFinite ? store.formatter.pressure($0) : nil } ?? "—")
                            .font(.headline.weight(.semibold))
                            .monospacedDigit()
                            .foregroundStyle(.primary)
                            .lineLimit(dynamicTypeSize >= .xxLarge ? nil : 1)
                            .minimumScaleFactor(0.85)
                            .fixedSize(horizontal: false, vertical: true)
                        if let trend = store.pressureTrend {
                            Text("\(trend.direction.label) \(store.formatter.pressureDelta(trend.deltaHpa, includeUnit: true))")
                                .font(.caption2)
                                .foregroundStyle(.secondary)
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
                    trend: store.pressureTrend,
                    hasRapidDrop: store.pressureHistory48h?.hasRapidDrop == true,
                    formatter: store.formatter
                ))
                .accessibilityHint(hasPressureHistory ? "Double-tap to \(showPressureChart ? "hide" : "show") 48-hour pressure chart." : "")
            }

            if showPressureChart, let history = store.pressureHistory48h, history.points.count >= 2 {
                pressureChartView(history)
            }
        }
    }

    private func windSubtitle(_ c: Consensus) -> String? {
        var parts: [String] = []
        if let dir = c.windDirection {
            parts.append(WindStream.compassPoint(dir))
        }
        if let gust = c.windGusts?.median {
            parts.append("Gusts \(store.formatter.detailed(gust, metric: .wind))")
        }
        return parts.isEmpty ? nil : parts.joined(separator: " · ")
    }

    private func metricTile(
        title: String,
        value: String,
        subtitle: String?,
        accessibilityLabelOverride: String? = nil
    ) -> some View {
        VStack(alignment: .leading, spacing: 2) {
            Text(title)
                .font(.caption.weight(.medium))
                .foregroundStyle(.secondary)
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
                    .foregroundStyle(.secondary)
                    .lineLimit(dynamicTypeSize >= .xxLarge ? nil : 1)
                    .minimumScaleFactor(0.85)
                    .fixedSize(horizontal: false, vertical: true)
            }
        }
        .frame(maxWidth: .infinity, alignment: .topLeading)
        .accessibilityElement(children: accessibilityLabelOverride != nil ? .ignore : .combine)
        .accessibilityLabel(accessibilityLabelOverride ?? [title, value, subtitle].compactMap { $0 }.joined(separator: ", "))
    }

    private func pressureChartView(_ history: PressureHistory48h) -> some View {
        let safeMin = history.minHpa.isFinite ? history.minHpa : 1000
        let safeMax = history.maxHpa.isFinite ? history.maxHpa : 1025
        let minP = safeMin - 1
        let maxP = safeMax + 1
        let span = max(maxP - minP, 1)
        let ruleColor = IOSTheme.hairline(scheme, contrast: contrast)
        let accentColor = IOSTheme.accent(scheme)

        return VStack(alignment: .leading, spacing: 6) {
            let chartTitle = Text("48h Barometric Pressure")
                .font(.caption.weight(.medium))
                .foregroundStyle(.secondary)
            let netText = Text("Net \(store.formatter.pressureDelta(history.netChangeHpa, includeUnit: true))")
                .font(.caption.weight(.medium))
                .monospacedDigit()
                .foregroundStyle(history.hasRapidDrop ? IOSTheme.warning(scheme) : .secondary)

            ViewThatFits(in: .horizontal) {
                HStack(spacing: 8) {
                    chartTitle.fixedSize(horizontal: true, vertical: false)
                    Spacer(minLength: 8)
                    netText.fixedSize(horizontal: true, vertical: false)
                }

                VStack(alignment: .leading, spacing: 2) {
                    chartTitle.fixedSize(horizontal: false, vertical: true)
                    netText.fixedSize(horizontal: false, vertical: true)
                }
            }
            Canvas { context, size in
                let pts = history.points
                guard size.width > 10, size.height > 12, !pts.isEmpty else { return }
                let minHour = pts.map(\.hourIndex).min() ?? 0
                let maxHour = pts.map(\.hourIndex).max() ?? minHour
                let hourSpan = max(maxHour - minHour, 1)

                func x(forHour hourIndex: Int) -> CGFloat {
                    if maxHour == minHour { return size.width / 2 }
                    return CGFloat(hourIndex - minHour) / CGFloat(hourSpan) * size.width
                }
                func y(_ p: Double) -> CGFloat {
                    let norm = min(max((p - minP) / span, 0), 1)
                    return size.height - 6 - CGFloat(norm) * (size.height - 12)
                }

                // 1013.25 hPa standard reference line when in range
                if (minP...maxP).contains(1013.25) {
                    let ry = y(1013.25)
                    var ref = Path()
                    ref.move(to: CGPoint(x: 0, y: ry))
                    ref.addLine(to: CGPoint(x: size.width, y: ry))
                    context.stroke(ref, with: .color(ruleColor), style: StrokeStyle(lineWidth: 0.7, dash: [3, 3]))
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
            }
            .environment(\.layoutDirection, .leftToRight)
            .frame(height: 64)
            .accessibilityElement(children: .ignore)
            .accessibilityLabel("48-hour barometric pressure chart, net change \(store.formatter.pressureDelta(history.netChangeHpa, includeUnit: true))")
        }
        .padding(12)
        .background(
            RoundedRectangle(cornerRadius: 10, style: .continuous)
                .fill(IOSTheme.elevated(scheme))
        )
    }

    // MARK: - Daylight Solar Arc & Moon Phase

    private func solarAndMoonSection(_ solar: SolarDay) -> some View {
        let titleView = Text("Daylight & Moon")
            .font(.footnote.weight(.semibold))
            .foregroundStyle(.secondary)
            .textCase(.uppercase)
            .tracking(0.5)
            .accessibilityAddTraits(.isHeader)

        let remainingView: AnyView = {
            if solar.isDaylight {
                return AnyView(
                    Text("\(UnitFormatter.duration(minutes: solar.remainingDaylightMinutes)) left")
                        .font(.caption.weight(.medium))
                        .monospacedDigit()
                        .foregroundStyle(.secondary)
                )
            } else if let until = solar.minutesUntilSunrise {
                return AnyView(
                    Text("Sunrise in \(UnitFormatter.duration(minutes: until))")
                        .font(.caption.weight(.medium))
                        .monospacedDigit()
                        .foregroundStyle(.secondary)
                )
            }
            return AnyView(EmptyView())
        }()

        let sunTimes = HStack(spacing: 16) {
            if let sunrise = solar.sunrise {
                Label(store.timeLabels.time(sunrise), systemImage: "sunrise.fill")
                    .font(.footnote.weight(.medium))
                    .monospacedDigit()
                    .foregroundStyle(.primary)
                    .accessibilityLabel("Sunrise \(store.timeLabels.time(sunrise))")
            }
            if let sunset = solar.sunset {
                Label(store.timeLabels.time(sunset), systemImage: "sunset.fill")
                    .font(.footnote.weight(.medium))
                    .monospacedDigit()
                    .foregroundStyle(.primary)
                    .accessibilityLabel("Sunset \(store.timeLabels.time(sunset))")
            }
        }

        let moonBadge = HStack(alignment: .firstTextBaseline, spacing: 5) {
            Image(systemName: moonSymbol(store.moon.kind))
                .font(.caption)
                .foregroundStyle(.secondary)
                .accessibilityHidden(true)
            Text("\(store.moon.kind.label) · \(store.moon.illuminationPct)%")
                .font(.caption)
                .monospacedDigit()
                .foregroundStyle(.secondary)
                .fixedSize(horizontal: false, vertical: true)
        }
        .accessibilityElement(children: .ignore)
        .accessibilityLabel("\(store.moon.kind.label), \(store.moon.illuminationPct) percent illuminated")

        return VStack(alignment: .leading, spacing: 12) {
            ViewThatFits(in: .horizontal) {
                HStack(spacing: 8) {
                    titleView
                        .fixedSize(horizontal: true, vertical: false)
                    Spacer(minLength: 8)
                    remainingView
                        .fixedSize(horizontal: true, vertical: false)
                }
                .frame(minHeight: 36)

                VStack(alignment: .leading, spacing: 4) {
                    titleView
                    remainingView
                }
            }

            solarArcCanvas(solar)
                .frame(height: 68)
                .accessibilityElement(children: .ignore)
                .accessibilityLabel(solarAccessibilityLabel(solar))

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
                                Label(store.timeLabels.time(sunrise), systemImage: "sunrise.fill")
                                    .font(.footnote.weight(.medium))
                                    .monospacedDigit()
                                    .foregroundStyle(.primary)
                            }
                            if let sunset = solar.sunset {
                                Label(store.timeLabels.time(sunset), systemImage: "sunset.fill")
                                    .font(.footnote.weight(.medium))
                                    .monospacedDigit()
                                    .foregroundStyle(.primary)
                            }
                        }
                    }
                    moonBadge
                }
            }

            if let golden = solar.eveningGoldenRange {
                Text("Golden hour \(store.timeLabels.range(from: golden.start, to: golden.end))")
                    .font(.caption)
                    .foregroundStyle(.secondary)
                    .monospacedDigit()
                    .fixedSize(horizontal: false, vertical: true)
            }
        }
    }

    private func solarAccessibilityLabel(_ solar: SolarDay) -> String {
        var parts = ["Solar daylight progress"]
        if solar.isDaylight {
            parts.append("\(UnitFormatter.duration(minutes: solar.remainingDaylightMinutes)) of daylight remaining")
        } else if let until = solar.minutesUntilSunrise {
            parts.append("sunrise in \(UnitFormatter.duration(minutes: until))")
        }
        if let sunrise = solar.sunrise {
            parts.append("sunrise at \(store.timeLabels.time(sunrise))")
        }
        if let sunset = solar.sunset {
            parts.append("sunset at \(store.timeLabels.time(sunset))")
        }
        return parts.joined(separator: ", ")
    }

    private func solarArcCanvas(_ solar: SolarDay) -> some View {
        let horizonColor = IOSTheme.hairline(scheme, contrast: contrast)
        let sunColor = Color(hex: scheme == .dark ? 0xF5BE41 : 0xD9820B)
        let nightArcColor = Color.secondary.opacity(scheme == .dark ? 0.34 : 0.28)

        return Canvas { context, size in
            guard size.width > 10, size.height > 12 else { return }
            let horizonY = size.height * 0.56
            let amplitude = size.height * 0.34
            var horizon = Path()
            horizon.move(to: CGPoint(x: 0, y: horizonY))
            horizon.addLine(to: CGPoint(x: size.width, y: horizonY))
            context.stroke(horizon, with: .color(horizonColor), lineWidth: 0.75)

            let steps = 72
            var dayArc = Path()
            var nightArc = Path()
            var prevPoint: CGPoint?
            var prevAbove = false
            for i in 0...steps {
                let frac = Double(i) / Double(steps)
                let x = CGFloat(frac) * size.width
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

            // Current sun position dot (clamped cleanly inside canvas bounds at all hours)
            let nowFrac = solar.dayFraction.isFinite ? min(max(solar.dayFraction, 0.03), 0.97) : 0.5
            let sx = CGFloat(nowFrac) * size.width
            let sAngle = (nowFrac - 0.5) * 2.0 * .pi
            let sy = min(max(horizonY - CGFloat(cos(sAngle)) * amplitude, 7), size.height - 7)
            context.fill(Path(ellipseIn: CGRect(x: sx - 5.5, y: sy - 5.5, width: 11, height: 11)), with: .color(IOSTheme.canvasHalo(scheme)))
            context.fill(Path(ellipseIn: CGRect(x: sx - 4, y: sy - 4, width: 8, height: 8)), with: .color(solar.isDaylight ? sunColor : .secondary))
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

        let titleView = Text("Air Quality")
            .font(.footnote.weight(.semibold))
            .foregroundStyle(.secondary)
            .textCase(.uppercase)
            .tracking(0.5)
            .accessibilityAddTraits(.isHeader)
        let scaleToggle = IOSSegmentedBar(items: AQIScale.allCases, selection: $store.aqiScale, compact: true) { $0.shortLabel }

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
                    .foregroundStyle(.secondary)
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
                    aqPill(label: "PM2.5", value: "\(UnitFormatter.fixed(pm25, 1)) µg/m³")
                }
                if let pm10 = point.pm10, pm10.isFinite {
                    aqPill(label: "PM10", value: "\(UnitFormatter.fixed(pm10, 1)) µg/m³")
                }
                if let o3 = point.ozone, o3.isFinite {
                    aqPill(label: "O₃", value: "\(Int(o3.rounded())) µg/m³")
                }
            }
        }
    }

    private func aqPill(label: String, value: String) -> some View {
        VStack(alignment: .leading, spacing: 1) {
            Text(label)
                .font(.caption2.weight(.medium))
                .foregroundStyle(.secondary)
            Text(value)
                .font(.footnote.weight(.medium))
                .monospacedDigit()
        }
        .accessibilityElement(children: .combine)
    }
}
