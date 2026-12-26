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
        if containerWidth > 0 && containerWidth < 340 {
            return 2
        }
        return 3
    }

    var body: some View {
        VStack(alignment: .leading, spacing: IOSTheme.sectionSpacing) {
            if let consensus = currentConsensus {
                atmosphereSection(consensus)
            }
            if let solar = store.solar {
                HairlineDivider()
                solarAndMoonSection(solar)
            }
            if store.showAirQuality, let aq = store.currentAirQualityPoint {
                HairlineDivider()
                airQualitySection(aq)
            }
        }
        .measureWidth($containerWidth)
    }

    // MARK: - Atmosphere Metrics + 48h Pressure Chart

    private func atmosphereSection(_ c: Consensus) -> some View {
        let cols = Array(repeating: GridItem(.flexible(), spacing: 12), count: gridColumnCount)
        return VStack(alignment: .leading, spacing: 12) {
            Text("Atmosphere")
                .font(.footnote.weight(.semibold))
                .foregroundStyle(.secondary)
                .textCase(.uppercase)
                .tracking(0.5)
                .accessibilityAddTraits(.isHeader)

            LazyVGrid(columns: cols, alignment: .leading, spacing: 14) {
                metricTile(
                    title: "Feels like",
                    value: c.apparentTemperature.map { store.formatter.temperature($0) } ?? "—",
                    subtitle: c.envelopes[.temperature].map { "Actual \(store.formatter.temperature($0.median))" }
                )
                metricTile(
                    title: "Humidity",
                    value: c.humidity.map { "\(Int($0.rounded()))%" } ?? "—",
                    subtitle: c.dewPoint.map { "Dew \(store.formatter.temperature($0)) · \(UnitFormatter.dewPointComfort($0))" }
                )
                metricTile(
                    title: "UV Index",
                    value: c.uvIndex.map { UnitFormatter.uvValue($0) } ?? "—",
                    subtitle: c.uvIndex.map { UnitFormatter.uvCategory($0) }
                )
                metricTile(
                    title: "Wind",
                    value: c.envelopes[.wind].map { store.formatter.detailed($0.median, metric: .wind) } ?? "—",
                    subtitle: windSubtitle(c)
                )
                metricTile(
                    title: "Cloud cover",
                    value: c.envelopes[.clouds].map { "\(Int($0.median.rounded()))%" } ?? "—",
                    subtitle: nil
                )
                Button {
                    withAnimation(.easeOut(duration: 0.18)) {
                        showPressureChart.toggle()
                    }
                } label: {
                    VStack(alignment: .leading, spacing: 2) {
                        HStack(spacing: 4) {
                            Text("Pressure")
                                .font(.caption.weight(.medium))
                                .foregroundStyle(.secondary)
                            if store.pressureHistory48h != nil {
                                Image(systemName: showPressureChart ? "chevron.up" : "chevron.down")
                                    .font(.caption2.weight(.semibold))
                                    .foregroundStyle(.secondary)
                                    .accessibilityHidden(true)
                            }
                        }
                        Text(c.surfacePressure.map { store.formatter.pressure($0) } ?? "—")
                            .font(.headline.weight(.semibold))
                            .monospacedDigit()
                            .foregroundStyle(.primary)
                        if let trend = store.pressureTrend {
                            Text("\(trend.direction.label) \(store.formatter.pressureDelta(trend.deltaHpa, includeUnit: true))")
                                .font(.caption2)
                                .foregroundStyle(.secondary)
                                .monospacedDigit()
                                .lineLimit(dynamicTypeSize.isAccessibilitySize ? nil : 1)
                        }
                    }
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .accessibilityElement(children: .combine)
                .accessibilityHint(store.pressureHistory48h != nil ? "Double-tap to \(showPressureChart ? "hide" : "show") 48-hour pressure chart." : "")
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

    private func metricTile(title: String, value: String, subtitle: String?) -> some View {
        VStack(alignment: .leading, spacing: 2) {
            Text(title)
                .font(.caption.weight(.medium))
                .foregroundStyle(.secondary)
            Text(value)
                .font(.headline.weight(.semibold))
                .monospacedDigit()
                .foregroundStyle(.primary)
                .lineLimit(dynamicTypeSize.isAccessibilitySize ? nil : 1)
                .minimumScaleFactor(0.85)
            if let subtitle {
                Text(subtitle)
                    .font(.caption2)
                    .foregroundStyle(.secondary)
                    .lineLimit(dynamicTypeSize.isAccessibilitySize ? nil : 1)
                    .minimumScaleFactor(0.85)
            }
        }
        .accessibilityElement(children: .combine)
    }

    private func pressureChartView(_ history: PressureHistory48h) -> some View {
        let minP = history.minHpa - 1
        let maxP = history.maxHpa + 1
        let span = max(maxP - minP, 1)
        let ruleColor = IOSTheme.hairline(scheme, contrast: contrast)

        return VStack(alignment: .leading, spacing: 6) {
            HStack {
                Text("48h Barometric Pressure")
                    .font(.caption.weight(.medium))
                    .foregroundStyle(.secondary)
                Spacer()
                Text("Net \(store.formatter.pressureDelta(history.netChangeHpa, includeUnit: true))")
                    .font(.caption.weight(.medium))
                    .monospacedDigit()
                    .foregroundStyle(history.hasRapidDrop ? IOSTheme.warning(scheme) : .secondary)
            }
            Canvas { context, size in
                guard size.width > 10, size.height > 12 else { return }
                let pts = history.points
                let n = max(pts.count - 1, 1)
                func x(_ i: Int) -> CGFloat { CGFloat(i) / CGFloat(n) * size.width }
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

                var curve = Path()
                for (i, pt) in pts.enumerated() where pt.medianHpa.isFinite {
                    let p = CGPoint(x: x(i), y: y(pt.medianHpa))
                    if curve.isEmpty { curve.move(to: p) } else { curve.addLine(to: p) }
                }
                context.stroke(curve, with: .color(IOSTheme.accent(scheme)), style: StrokeStyle(lineWidth: 2, lineCap: .round, lineJoin: .round))
            }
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

        let moonBadge = HStack(spacing: 5) {
            Image(systemName: moonSymbol(store.moon.kind))
                .font(.caption)
                .foregroundStyle(.secondary)
                .accessibilityHidden(true)
            Text("\(store.moon.kind.label) · \(store.moon.illuminationPct)%")
                .font(.caption)
                .monospacedDigit()
                .foregroundStyle(.secondary)
        }
        .accessibilityElement(children: .ignore)
        .accessibilityLabel("\(store.moon.kind.label), \(store.moon.illuminationPct) percent illuminated")

        return VStack(alignment: .leading, spacing: 12) {
            if dynamicTypeSize.isAccessibilitySize {
                VStack(alignment: .leading, spacing: 4) {
                    titleView
                    remainingView
                }
            } else {
                HStack {
                    titleView
                    Spacer()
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
                    sunTimes
                    moonBadge
                }
            }

            if let golden = solar.eveningGoldenRange {
                Text("Golden hour \(store.timeLabels.range(from: golden.start, to: golden.end))")
                    .font(.caption)
                    .foregroundStyle(.secondary)
                    .monospacedDigit()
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

        return Canvas { context, size in
            guard size.width > 10, size.height > 12 else { return }
            let horizonY = size.height * 0.68
            var horizon = Path()
            horizon.move(to: CGPoint(x: 0, y: horizonY))
            horizon.addLine(to: CGPoint(x: size.width, y: horizonY))
            context.stroke(horizon, with: .color(horizonColor), lineWidth: 0.75)

            let steps = 48
            var arc = Path()
            for i in 0...steps {
                let frac = Double(i) / Double(steps)
                let x = CGFloat(frac) * size.width
                let angle = (frac - 0.5) * 2.0 * .pi
                let y = horizonY - CGFloat(cos(angle)) * (size.height * 0.48)
                if i == 0 { arc.move(to: CGPoint(x: x, y: y)) } else { arc.addLine(to: CGPoint(x: x, y: y)) }
            }
            context.stroke(arc, with: .color(sunColor.opacity(0.65)), style: StrokeStyle(lineWidth: 2, lineCap: .round))

            // Current sun position dot
            let nowFrac = min(max(solar.dayFraction, 0), 1)
            let sx = CGFloat(nowFrac) * size.width
            let sAngle = (nowFrac - 0.5) * 2.0 * .pi
            let sy = horizonY - CGFloat(cos(sAngle)) * (size.height * 0.48)
            context.fill(Path(ellipseIn: CGRect(x: sx - 5.5, y: sy - 5.5, width: 11, height: 11)), with: .color(IOSTheme.canvasHalo(scheme)))
            context.fill(Path(ellipseIn: CGRect(x: sx - 4, y: sy - 4, width: 8, height: 8)), with: .color(solar.isDaylight ? sunColor : .secondary))
        }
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
                HStack(alignment: .firstTextBaseline, spacing: 6) {
                    Text("\(aqi)")
                        .font(.title2.weight(.semibold))
                        .monospacedDigit()
                        .foregroundStyle(badgeColor)
                    Text(AirQualityMetrics.categoryLabel(aqi: aqi, scale: scale))
                        .font(.subheadline.weight(.medium))
                        .foregroundStyle(.primary)
                }
                .accessibilityElement(children: .combine)
            }
        }

        let pollenText = Group {
            if pollen.isAvailable, let dominant = pollen.dominantType {
                Text("\(dominant) pollen · \(pollen.level.label)")
                    .font(.caption.weight(.medium))
                    .foregroundStyle(.secondary)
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
                HStack {
                    titleView
                    Spacer()
                    scaleToggle
                }
                HStack(spacing: 14) {
                    aqiBadge
                    Spacer()
                    pollenText
                }
            }

            LazyVGrid(columns: [GridItem(.adaptive(minimum: dynamicTypeSize.isAccessibilitySize ? 130 : 90), spacing: 12)], alignment: .leading, spacing: 8) {
                if let pm25 = point.pm25 {
                    aqPill(label: "PM2.5", value: "\(UnitFormatter.fixed(pm25, 1)) µg/m³")
                }
                if let pm10 = point.pm10 {
                    aqPill(label: "PM10", value: "\(UnitFormatter.fixed(pm10, 1)) µg/m³")
                }
                if let o3 = point.ozone {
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
