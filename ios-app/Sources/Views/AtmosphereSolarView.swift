// SPDX-License-Identifier: LGPL-3.0-only
import SwiftUI

/// Atmosphere metrics, 48-hour barometric pressure trend, Daylight solar arc, Moon phase, and Air Quality & Pollen.
struct AtmosphereSolarView: View {
    @ObservedObject var store: IOSWeatherStore

    @Environment(\.colorScheme) private var scheme
    @Environment(\.colorSchemeContrast) private var contrast
    @State private var showPressureChart = false

    private var currentConsensus: Consensus? {
        store.comparison?.consensus.first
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
    }

    // MARK: - Atmosphere Metrics + 48h Pressure Chart

    private func atmosphereSection(_ c: Consensus) -> some View {
        VStack(alignment: .leading, spacing: 12) {
            Text("Atmosphere")
                .font(.system(size: 13, weight: .semibold))
                .foregroundStyle(.secondary)
                .textCase(.uppercase)
                .tracking(0.5)
                .accessibilityAddTraits(.isHeader)

            let cols = [GridItem(.flexible(), spacing: 12), GridItem(.flexible(), spacing: 12), GridItem(.flexible(), spacing: 12)]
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
                                .font(.system(size: 11.5, weight: .medium))
                                .foregroundStyle(.secondary)
                            if store.pressureHistory48h != nil {
                                Image(systemName: showPressureChart ? "chevron.up" : "chevron.down")
                                    .font(.system(size: 9, weight: .semibold))
                                    .foregroundStyle(.tertiary)
                            }
                        }
                        Text(c.surfacePressure.map { store.formatter.pressure($0) } ?? "—")
                            .font(.system(size: 16, weight: .semibold))
                            .monospacedDigit()
                            .foregroundStyle(.primary)
                        if let trend = store.pressureTrend {
                            Text("\(trend.direction.label) \(store.formatter.pressureDelta(trend.deltaHpa, includeUnit: true))")
                                .font(.system(size: 11))
                                .foregroundStyle(.secondary)
                                .monospacedDigit()
                                .lineLimit(1)
                        }
                    }
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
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
                .font(.system(size: 11.5, weight: .medium))
                .foregroundStyle(.secondary)
            Text(value)
                .font(.system(size: 16, weight: .semibold))
                .monospacedDigit()
                .foregroundStyle(.primary)
                .lineLimit(1)
                .minimumScaleFactor(0.85)
            if let subtitle {
                Text(subtitle)
                    .font(.system(size: 11))
                    .foregroundStyle(.secondary)
                    .lineLimit(1)
                    .minimumScaleFactor(0.85)
            }
        }
    }

    private func pressureChartView(_ history: PressureHistory48h) -> some View {
        let minP = history.minHpa - 1
        let maxP = history.maxHpa + 1
        let span = max(maxP - minP, 1)
        let ruleColor = IOSTheme.hairline(scheme, contrast: contrast)

        return VStack(alignment: .leading, spacing: 6) {
            HStack {
                Text("48h Barometric Pressure")
                    .font(.system(size: 12, weight: .medium))
                    .foregroundStyle(.secondary)
                Spacer()
                Text("Net \(store.formatter.pressureDelta(history.netChangeHpa, includeUnit: true))")
                    .font(.system(size: 12, weight: .medium))
                    .monospacedDigit()
                    .foregroundStyle(history.hasRapidDrop ? IOSTheme.warning(scheme) : .secondary)
            }
            Canvas { context, size in
                let pts = history.points
                let n = max(pts.count - 1, 1)
                func x(_ i: Int) -> CGFloat { CGFloat(i) / CGFloat(n) * size.width }
                func y(_ p: Double) -> CGFloat { size.height - 6 - CGFloat((p - minP) / span) * (size.height - 12) }

                // 1013.25 hPa standard reference line when in range
                if (minP...maxP).contains(1013.25) {
                    let ry = y(1013.25)
                    var ref = Path()
                    ref.move(to: CGPoint(x: 0, y: ry))
                    ref.addLine(to: CGPoint(x: size.width, y: ry))
                    context.stroke(ref, with: .color(ruleColor), style: StrokeStyle(lineWidth: 0.7, dash: [3, 3]))
                }

                var curve = Path()
                for (i, pt) in pts.enumerated() {
                    let p = CGPoint(x: x(i), y: y(pt.medianHpa))
                    if i == 0 { curve.move(to: p) } else { curve.addLine(to: p) }
                }
                context.stroke(curve, with: .color(IOSTheme.accent(scheme)), style: StrokeStyle(lineWidth: 2, lineCap: .round, lineJoin: .round))
            }
            .frame(height: 64)
        }
        .padding(12)
        .background(
            RoundedRectangle(cornerRadius: 10, style: .continuous)
                .fill(IOSTheme.elevated(scheme))
        )
    }

    // MARK: - Daylight Solar Arc & Moon Phase

    private func solarAndMoonSection(_ solar: SolarDay) -> some View {
        VStack(alignment: .leading, spacing: 12) {
            HStack {
                Text("Daylight & Moon")
                    .font(.system(size: 13, weight: .semibold))
                    .foregroundStyle(.secondary)
                    .textCase(.uppercase)
                    .tracking(0.5)
                    .accessibilityAddTraits(.isHeader)
                Spacer()
                if solar.isDaylight {
                    Text("\(UnitFormatter.duration(minutes: solar.remainingDaylightMinutes)) left")
                        .font(.system(size: 12, weight: .medium))
                        .monospacedDigit()
                        .foregroundStyle(.secondary)
                } else if let until = solar.minutesUntilSunrise {
                    Text("Sunrise in \(UnitFormatter.duration(minutes: until))")
                        .font(.system(size: 12, weight: .medium))
                        .monospacedDigit()
                        .foregroundStyle(.secondary)
                }
            }

            solarArcCanvas(solar)
                .frame(height: 68)

            HStack(spacing: 16) {
                if let sunrise = solar.sunrise {
                    Label(store.timeLabels.time(sunrise), systemImage: "sunrise.fill")
                        .font(.system(size: 12.5, weight: .medium))
                        .monospacedDigit()
                        .foregroundStyle(.primary)
                }
                if let sunset = solar.sunset {
                    Label(store.timeLabels.time(sunset), systemImage: "sunset.fill")
                        .font(.system(size: 12.5, weight: .medium))
                        .monospacedDigit()
                        .foregroundStyle(.primary)
                }
                Spacer()
                HStack(spacing: 5) {
                    Image(systemName: moonSymbol(store.moon.kind))
                        .font(.system(size: 12))
                        .foregroundStyle(.secondary)
                    Text("\(store.moon.kind.label) · \(store.moon.illuminationPct)%")
                        .font(.system(size: 12))
                        .monospacedDigit()
                        .foregroundStyle(.secondary)
                }
            }

            if let golden = solar.eveningGoldenRange {
                Text("Golden hour \(store.timeLabels.range(from: golden.start, to: golden.end))")
                    .font(.system(size: 12))
                    .foregroundStyle(.secondary)
                    .monospacedDigit()
            }
        }
    }

    private func solarArcCanvas(_ solar: SolarDay) -> some View {
        let horizonColor = IOSTheme.hairline(scheme, contrast: contrast)
        let sunColor = Color(hex: scheme == .dark ? 0xF5BE41 : 0xD9820B)

        return Canvas { context, size in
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

        return VStack(alignment: .leading, spacing: 10) {
            HStack {
                Text("Air Quality")
                    .font(.system(size: 13, weight: .semibold))
                    .foregroundStyle(.secondary)
                    .textCase(.uppercase)
                    .tracking(0.5)
                    .accessibilityAddTraits(.isHeader)
                Spacer()
                IOSSegmentedBar(items: AQIScale.allCases, selection: $store.aqiScale, compact: true) { $0.shortLabel }
            }

            HStack(spacing: 14) {
                if let aqi {
                    let badgeColor = IOSTheme.aqiColor(aqi, scale: scale, scheme: scheme)
                    HStack(alignment: .firstTextBaseline, spacing: 6) {
                        Text("\(aqi)")
                            .font(.system(size: 28, weight: .semibold))
                            .monospacedDigit()
                            .foregroundStyle(badgeColor)
                        Text(AirQualityMetrics.categoryLabel(aqi: aqi, scale: scale))
                            .font(.system(size: 14, weight: .medium))
                            .foregroundStyle(.primary)
                    }
                }
                Spacer()
                if pollen.isAvailable, let dominant = pollen.dominantType {
                    Text("\(dominant) pollen · \(pollen.level.label)")
                        .font(.system(size: 12, weight: .medium))
                        .foregroundStyle(.secondary)
                }
            }

            HStack(spacing: 16) {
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
                .font(.system(size: 10.5, weight: .medium))
                .foregroundStyle(.secondary)
            Text(value)
                .font(.system(size: 12.5, weight: .medium))
                .monospacedDigit()
        }
    }
}
