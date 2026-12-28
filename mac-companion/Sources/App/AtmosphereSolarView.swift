// SPDX-License-Identifier: LGPL-3.0-only
import SwiftUI

/// Minimalist Atmosphere & Solar card: astronomical solar daylight arc (sunrise, solar noon, sunset,
/// remaining daylight) plus a hairline-separated 2x2 grid for Feels Like, Dew Point, Pressure & 3h trend,
/// and UV Index. Live-syncs with the scrubbed/pinned hour or current conditions.
struct AtmosphereSolarSection: View {
    @ObservedObject var store: WeatherStore
    @ObservedObject var scrubber: Scrubber
    let comparison: Comparison

    @Environment(\.colorScheme) private var scheme
    @Environment(\.layoutDirection) private var layoutDirection
    @Environment(\.colorSchemeContrast) private var contrast
    @Environment(\.displayAccessibility) private var displayAccessibility
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var isPressureHovered = false
    @State private var isAQIHovered = false

    private var effectiveContrast: ColorSchemeContrast {
        displayAccessibility?.resolvedContrast(contrast) ?? contrast
    }

    private var secondaryInk: Color {
        effectiveContrast == .increased ? Color.primary.opacity(0.80) : Color.secondary
    }

    var body: some View {
        let count = comparison.consensus.count
        if count > 0, let city = store.city {
            let activeHour = scrubber.hour.flatMap { $0 >= 0 && $0 < count ? $0 : nil }
            let index = activeHour ?? 0
            let consensus = comparison.consensus[index]
            let isInspecting = activeHour != nil
            let hourDate = comparison.grid.time(at: index)
            let referenceDate: Date = {
                if isInspecting { return hourDate }
                let now = Date()
                return abs(now.timeIntervalSince(hourDate)) < 2 * secondsPerHour ? now : hourDate
            }()
            let solarDay = SolarCurveCache.solarDay(
                cityID: city.id,
                at: referenceDate,
                latitude: city.latitude,
                longitude: city.longitude,
                timeZone: city.timeZone
            )
            let moonPhase = Solar.moonPhase(at: referenceDate)
            let elevationCurve = SolarCurveCache.curve(
                cityID: city.id,
                dayStart: solarDay.dayStart,
                dayEnd: solarDay.dayEnd,
                latitude: city.latitude,
                longitude: city.longitude
            )
            let pressureHistory = store.demoPressureHistory ?? store.pressureHistory48h ?? ConsensusEngine.pressureHistory48h(in: comparison)
            let demoPressurePoint = store.demoPressureHistory?.points.first(where: { $0.hourIndex == index })
            let trend: PressureTrend? = {
                if let delta = demoPressurePoint?.delta3hHpa {
                    let direction: PressureTrendDirection = delta >= 1.0 ? .rising : (delta <= -1.0 ? .falling : .steady)
                    return PressureTrend(direction: direction, deltaHpa: delta)
                }
                return ConsensusEngine.pressureTrend(in: comparison, at: index)
            }()
            let actualTemp = consensus[.temperature]?.median
            let feelsLike = consensus.apparentTemperature ?? actualTemp
            let dewPoint = consensus.dewPoint
            let humidity = consensus.humidity
            let pressure = demoPressurePoint?.medianHpa ?? consensus.surfacePressure
            let modelUV = consensus.uvIndex.map { solarDay.isDaylight ? $0 : 0.0 }
            let resolvedUV = modelUV ?? Solar.estimateUVIndex(
                elevation: solarDay.currentElevation,
                cloudCover: consensus[.clouds]?.median
            )
            let peakUVInfo = SolarCurveCache.peakUV(
                cityID: city.id,
                dayStart: solarDay.dayStart,
                dayEnd: solarDay.dayEnd,
                source: store.extendedComparison ?? comparison,
                latitude: city.latitude,
                longitude: city.longitude
            )
            let airQualityPoint: AirQualityPoint? = store.showAirQuality
                ? store.airQuality?.point(nearestTo: hourDate)
                : nil
            let hairlineColor = Theme.border(scheme, contrast: effectiveContrast)
            let hairlineSize: CGFloat = effectiveContrast == .increased ? 1 : 0.5

            VStack(alignment: .leading, spacing: 10) {
                // Header
                HStack(alignment: .firstTextBaseline) {
                    SectionEyebrow("Atmosphere & solar")
                    Spacer(minLength: 6)
                    Text(contextLabel(isInspecting: isInspecting, hourDate: hourDate, solarDay: solarDay))
                        .font(.system(size: 10, weight: isInspecting ? .semibold : .medium))
                        .monospacedDigit()
                        .foregroundStyle(isInspecting ? Color.primary : secondaryInk)
                }

                // Solar Daylight Arc Canvas + Sunrise / Daylight / Sunset + Golden/Blue Hour & Moon Phase
                SolarDaylightArcView(
                    solarDay: solarDay,
                    moonPhase: moonPhase,
                    elevationCurve: elevationCurve,
                    labels: store.timeLabels,
                    comparison: comparison,
                    scrubber: scrubber,
                    isInspecting: isInspecting,
                    contrast: effectiveContrast
                )

                Rectangle()
                    .fill(hairlineColor)
                    .frame(height: hairlineSize)

                // 2x2 Minimalist Atmosphere Grid
                VStack(spacing: 0) {
                    HStack(alignment: .top, spacing: 0) {
                        feelsLikeCell(feelsLike: feelsLike, actualTemp: actualTemp)
                            .frame(maxWidth: .infinity, alignment: .topLeading)
                            .padding(.trailing, 10)
                            .padding(.bottom, 8)

                        Rectangle()
                            .fill(hairlineColor)
                            .frame(width: hairlineSize)

                        dewPointCell(dewPoint: dewPoint, humidity: humidity)
                            .frame(maxWidth: .infinity, alignment: .topLeading)
                            .padding(.leading, 10)
                            .padding(.bottom, 8)
                    }
                    .fixedSize(horizontal: false, vertical: true)

                    Rectangle()
                        .fill(hairlineColor)
                        .frame(height: hairlineSize)

                    HStack(alignment: .top, spacing: 0) {
                        pressureCell(
                            pressure: pressure,
                            trend: trend,
                            canToggleChart: pressureHistory != nil,
                            isChartExpanded: store.showPressureChart && pressureHistory != nil,
                            hasRapidDrop: pressureHistory?.hasRapidDrop == true
                        )
                            .frame(maxWidth: .infinity, alignment: .topLeading)
                            .padding(.trailing, 10)
                            .padding(.top, 8)

                        Rectangle()
                            .fill(hairlineColor)
                            .frame(width: hairlineSize)

                        uvCell(
                            uv: resolvedUV,
                            peakUV: peakUVInfo?.peak,
                            peakUVTime: peakUVInfo.flatMap { $0.peak >= 1.0 ? store.timeLabels.time($0.time) : nil },
                            isEstimated: modelUV == nil
                        )
                            .frame(maxWidth: .infinity, alignment: .topLeading)
                            .padding(.leading, 10)
                            .padding(.top, 8)
                    }
                    .fixedSize(horizontal: false, vertical: true)
                }

                if store.showPressureChart, let pressureHistory {
                    Rectangle()
                        .fill(hairlineColor)
                        .frame(height: hairlineSize)

                    BarometricPressureChartView(
                        history: pressureHistory,
                        scrubber: scrubber,
                        formatter: store.formatter,
                        labels: store.timeLabels,
                        scheme: scheme,
                        contrast: effectiveContrast,
                        onSelectHour: { hour in store.toggleInsightHour(hour) },
                        onPinHour: { hour, allowToggleOff in
                            scrubber.isHoveringMatrix = false
                            if store.selectedDayIndex != nil {
                                store.toggleInsightHour(hour)
                            } else if allowToggleOff && scrubber.pinned == hour {
                                scrubber.pinned = nil
                                scrubber.hovered = nil
                            } else {
                                scrubber.pinned = hour
                                scrubber.hovered = nil
                            }
                        }
                    )
                    .transition(.opacity)
                }

                if let airQualityPoint {
                    Rectangle()
                        .fill(hairlineColor)
                        .frame(height: hairlineSize)

                    airQualityBlock(point: airQualityPoint)
                }
            }
            .padding(Theme.cardPadding)
            .card()
        }
    }

    private func contextLabel(isInspecting: Bool, hourDate: Date, solarDay: SolarDay) -> String {
        if isInspecting {
            return store.timeLabels.dayTime(hourDate)
        }
        if let noon = solarDay.solarNoon {
            return "Solar noon \(store.timeLabels.time(noon))"
        }
        return ""
    }

    // MARK: - Cells

    private func feelsLikeCell(feelsLike: Double?, actualTemp: Double?) -> some View {
        let value = feelsLike.map { store.formatter.temperature($0) } ?? "–"
        let subtitle: String = {
            guard let feelsLike, let actualTemp else { return "Apparent temp" }
            let diff = store.formatter.temperature.convertDelta(feelsLike - actualTemp)
            if abs(diff) < 0.6 { return "Matches actual" }
            let mag = Int(abs(diff).rounded())
            return diff < 0 ? "\(mag)° colder than actual" : "\(mag)° warmer than actual"
        }()

        return VStack(alignment: .leading, spacing: 2) {
            cellEyebrow("Feels like")
            Text(value)
                .font(.system(size: 16, weight: .semibold))
                .monospacedDigit()
            Text(subtitle)
                .font(.system(size: 10.5))
                .foregroundStyle(secondaryInk)
                .lineLimit(1)
        }
        .accessibilityElement(children: .combine)
        .accessibilityLabel("Feels like \(value), \(subtitle)")
    }

    private func dewPointCell(dewPoint: Double?, humidity: Double?) -> some View {
        let value = dewPoint.map { store.formatter.temperature($0) } ?? "–"
        let subtitle: String = {
            var parts: [String] = []
            if let dewPoint { parts.append(UnitFormatter.dewPointComfort(dewPoint)) }
            if let humidity { parts.append("\(Int(humidity.rounded()))% RH") }
            return parts.isEmpty ? "Moisture point" : parts.joined(separator: " · ")
        }()
        let level: Int = {
            guard let dewPoint else { return 0 }
            if dewPoint < 10 { return 1 }
            if dewPoint < 16 { return 2 }
            if dewPoint < 21 { return 3 }
            return 4
        }()
        let dotColor = scheme == .dark ? Color(hex: 0x47C5D6) : Color(hex: 0x1A8C9C)

        return VStack(alignment: .leading, spacing: 2) {
            cellEyebrow("Dew point")
            HStack(spacing: 6) {
                Text(value)
                    .font(.system(size: 16, weight: .semibold))
                    .monospacedDigit()
                if dewPoint != nil {
                    HStack(spacing: 2.5) {
                        ForEach(0..<4, id: \.self) { idx in
                            Circle()
                                .fill(idx < level ? dotColor : Color.primary.opacity(0.14))
                                .frame(width: 4.5, height: 4.5)
                        }
                    }
                }
            }
            Text(subtitle)
                .font(.system(size: 10.5))
                .monospacedDigit()
                .foregroundStyle(secondaryInk)
                .lineLimit(1)
        }
        .accessibilityElement(children: .combine)
        .accessibilityLabel(
            AccessibilityFormatting.dewPointLabel(dewPoint: dewPoint, humidity: humidity, formatter: store.formatter)
        )
    }

    private func pressureCell(
        pressure: Double?,
        trend: PressureTrend?,
        canToggleChart: Bool,
        isChartExpanded: Bool,
        hasRapidDrop: Bool
    ) -> some View {
        let value = pressure.map { UnitFormatter.nonBreakingUnits(store.formatter.pressure($0)) } ?? "–"
        let subtitle = trend.map {
            UnitFormatter.nonBreakingUnits("\($0.direction.label) · \(store.formatter.pressureDelta($0.deltaHpa)) / 3 h")
        } ?? "Sea-level pressure"
        let arrowColor: Color = {
            switch trend?.direction {
            case .rising: return Theme.color(for: .high, scheme: scheme)
            case .falling: return Theme.color(for: .medium, scheme: scheme)
            default: return secondaryInk
            }
        }()
        let triggerInk: Color = (isChartExpanded || isPressureHovered) ? Color.primary : secondaryInk

        let content = VStack(alignment: .leading, spacing: 2) {
            HStack(alignment: .center, spacing: 4) {
                cellEyebrow("Pressure")
                Spacer(minLength: 4)
                if canToggleChart {
                    HStack(spacing: 3) {
                        if hasRapidDrop {
                            Circle()
                                .fill(Theme.color(for: .low, scheme: scheme))
                                .frame(width: 4.5, height: 4.5)
                                .accessibilityHidden(true)
                        }
                        Text("48\u{00A0}h")
                            .font(.system(size: 10, weight: isChartExpanded ? .semibold : .medium))
                            .monospacedDigit()
                            .foregroundStyle(triggerInk)
                        Image(systemName: isChartExpanded ? "chevron.up" : "chevron.down")
                            .font(.system(size: 7.5, weight: .semibold))
                            .foregroundStyle(triggerInk)
                            .accessibilityHidden(true)
                    }
                    .padding(.horizontal, 4)
                    .padding(.vertical, 0.5)
                    .background(
                        RoundedRectangle(cornerRadius: 4, style: .continuous)
                            .fill(isPressureHovered ? Theme.innerWash(scheme, isHovered: true) : Color.clear)
                    )
                }
            }
            .frame(height: 14)
            HStack(spacing: 5) {
                Text(value)
                    .font(.system(size: 16, weight: .semibold))
                    .monospacedDigit()
                    .lineLimit(1)
                    .minimumScaleFactor(0.82)
                if let trend {
                    PressureTrendArrowCanvas(direction: trend.direction, color: arrowColor)
                        .frame(width: 13, height: 13)
                }
            }
            Text(subtitle)
                .font(.system(size: 10.5))
                .monospacedDigit()
                .foregroundStyle(secondaryInk)
                .lineLimit(1)
                .minimumScaleFactor(0.85)
        }

        return Group {
            if canToggleChart {
                Button {
                    if reduceMotion {
                        store.showPressureChart.toggle()
                    } else {
                        withAnimation(.easeInOut(duration: 0.16)) {
                            store.showPressureChart.toggle()
                        }
                    }
                } label: {
                    content.contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .keyboardFocusRing(
                    cornerRadius: Theme.controlRadius,
                    inset: -3,
                    demoTarget: .pressureToggle
                )
                .onHover { isPressureHovered = $0 }
                .help(isChartExpanded ? "Hide 48-hour pressure curve" : "Show 48-hour barometric pressure curve")
                .accessibilityLabel(
                    AccessibilityFormatting.pressureLabel(
                        pressure: pressure,
                        trend: trend,
                        hasRapidDrop: hasRapidDrop,
                        formatter: store.formatter
                    )
                )
                .accessibilityValue(isChartExpanded ? "48-hour chart expanded" : "48-hour chart collapsed")
                .accessibilityHint(isChartExpanded ? "Click to hide 48-hour barometric pressure chart" : "Click to show 48-hour barometric pressure chart")
            } else {
                content
                    .accessibilityElement(children: .combine)
                    .accessibilityLabel(
                        AccessibilityFormatting.pressureLabel(
                            pressure: pressure,
                            trend: trend,
                            hasRapidDrop: false,
                            formatter: store.formatter
                        )
                    )
            }
        }
    }

    private func uvCell(uv: Double, peakUV: Double?, peakUVTime: String?, isEstimated: Bool) -> some View {
        let value = UnitFormatter.uvValue(uv)
        var parts = [UnitFormatter.uvCategory(uv)]
        if let peakUV, peakUV >= 0.5 {
            if let peakUVTime {
                parts.append("Peak \(UnitFormatter.uvValue(peakUV)) · \(peakUVTime)")
            } else {
                parts.append("Peak \(UnitFormatter.uvValue(peakUV))")
            }
        }
        if isEstimated {
            parts.append("Est.")
        }
        let subtitle = parts.joined(separator: " · ")

        return VStack(alignment: .leading, spacing: 2) {
            cellEyebrow("UV index")
            HStack(spacing: 7) {
                Text(value)
                    .font(.system(size: 16, weight: .semibold))
                    .monospacedDigit()
                UVScaleBarCanvas(uv: uv, scheme: scheme)
                    .frame(maxWidth: .infinity)
                    .frame(height: 10)
            }
            Text(subtitle)
                .font(.system(size: 10.5))
                .monospacedDigit()
                .foregroundStyle(secondaryInk)
                .lineLimit(1)
                .minimumScaleFactor(0.82)
        }
        .accessibilityElement(children: .combine)
        .accessibilityLabel(
            AccessibilityFormatting.uvLabel(
                uv: uv,
                peakUV: peakUV,
                peakUVTime: peakUVTime,
                isEstimated: isEstimated
            )
        )
    }

    private func airQualityBlock(point: AirQualityPoint) -> some View {
        let resolvedScale = point.resolvedScale(preferring: store.aqiScale)
        let aqi = point.aqiValue(for: store.aqiScale)
        let canSwitch = point.europeanAQI != nil && point.usAQI != nil
        let category = aqi.map { AirQualityMetrics.categoryLabel(aqi: $0, scale: resolvedScale) }
        let tier = aqi.map { AirQualityMetrics.severityTier(aqi: $0, scale: resolvedScale) } ?? 0
        let accent = aqiTierColor(tier)
        let pollen = point.pollenSummary

        var details: [String] = []
        if let pm25 = point.pm25 {
            details.append("PM2.5 \(UnitFormatter.fixed(pm25, 1)) µg/m³")
        }
        if let ozone = point.ozone {
            details.append("O₃ \(Int(ozone.rounded())) µg/m³")
        }
        if pollen.isAvailable {
            if let kind = pollen.dominantType, pollen.level != .none {
                details.append("\(kind) pollen: \(pollen.level.label)")
            } else {
                details.append("Pollen: None")
            }
        } else if let pm10 = point.pm10 {
            details.append("PM10 \(Int(pm10.rounded())) µg/m³")
        }
        let detailLine = details.joined(separator: " · ")

        let a11ySummary: String = {
            var parts: [String] = []
            if let aqi, let category {
                parts.append("Air quality \(aqi), \(category), \(resolvedScale.displayName)")
            } else {
                parts.append("Air quality")
            }
            if !details.isEmpty { parts.append(details.joined(separator: ", ")) }
            return parts.joined(separator: ". ")
        }()

        return VStack(alignment: .leading, spacing: 4) {
            HStack(alignment: .center, spacing: 6) {
                cellEyebrow("Air quality")
                Spacer(minLength: 4)
                if canSwitch {
                    Button {
                        store.aqiScale = store.aqiScale == .european ? .us : .european
                    } label: {
                        HStack(spacing: 3) {
                            Text(resolvedScale.shortLabel)
                                .font(.system(size: 10, weight: .medium))
                            Image(systemName: "chevron.up.chevron.down")
                                .font(.system(size: 7.5, weight: .semibold))
                                .accessibilityHidden(true)
                        }
                        .foregroundStyle(isAQIHovered ? Color.primary : secondaryInk)
                        .padding(.horizontal, 4)
                        .padding(.vertical, 1)
                        .background(
                            RoundedRectangle(cornerRadius: 4, style: .continuous)
                                .fill(isAQIHovered ? Theme.innerWash(scheme, isHovered: true) : Color.clear)
                        )
                        .contentShape(Rectangle())
                    }
                    .buttonStyle(.plain)
                    .keyboardFocusRing(cornerRadius: 4, inset: -1, demoTarget: .aqiScaleToggle)
                    .onHover { isAQIHovered = $0 }
                    .help("Switch between European AQI and US AQI")
                    .accessibilityLabel("AQI scale: \(resolvedScale.displayName). Switch scale")
                } else {
                    Text(resolvedScale.shortLabel)
                        .font(.system(size: 10, weight: .medium))
                        .foregroundStyle(secondaryInk)
                }
            }
            .frame(height: 14)

            VStack(alignment: .leading, spacing: 3) {
                HStack(spacing: 8) {
                    Text(aqi.map(String.init) ?? "–")
                        .font(.system(size: 16, weight: .semibold))
                        .monospacedDigit()
                    if let category {
                        Text(category)
                            .font(.system(size: 11, weight: .medium))
                            .foregroundStyle(accent)
                            .lineLimit(1)
                    }
                    if let aqi {
                        AQIScaleBarCanvas(
                            fraction: AirQualityMetrics.scaleFraction(aqi: aqi, scale: resolvedScale),
                            accent: accent,
                            scheme: scheme
                        )
                        .frame(maxWidth: .infinity)
                        .frame(height: 10)
                    }
                }
                if !detailLine.isEmpty {
                    Text(UnitFormatter.nonBreakingUnits(detailLine))
                        .font(.system(size: 10.5))
                        .monospacedDigit()
                        .foregroundStyle(secondaryInk)
                        .lineLimit(2)
                        .fixedSize(horizontal: false, vertical: true)
                }
            }
            .accessibilityElement(children: .combine)
            .accessibilityLabel(a11ySummary)
        }
    }

    private func aqiTierColor(_ tier: Int) -> Color {
        switch tier {
        case 0: return Theme.color(for: .high, scheme: scheme)
        case 1: return Theme.color(for: .medium, scheme: scheme)
        case 2: return scheme == .dark ? Color(hex: 0xFF8148) : Color(hex: 0xEC6A2C)
        case 3: return Theme.color(for: .low, scheme: scheme)
        default: return scheme == .dark ? Color(hex: 0xB36BFF) : Color(hex: 0x7B2CBF)
        }
    }

    private func cellEyebrow(_ title: String) -> some View {
        Text(title)
            .textCase(.uppercase)
            .font(.system(size: 9, weight: .semibold))
            .tracking(0.6)
            .foregroundStyle(secondaryInk)
            .frame(height: 14, alignment: .leading)
    }
}

/// Memoizes per-day solar boundaries (sunrise/sunset/twilight), elevation curves, and daily peak UV
/// on the main actor so pointer scrubbing across hours of the same day avoids redundant astronomical sweeps.
@MainActor
private enum SolarCurveCache {
    private struct DayKey: Hashable {
        let cityID: Int
        let latE3: Int
        let lonE3: Int
        let dayStart: TimeInterval
        let tzID: String
    }

    private struct CurveKey: Hashable {
        let cityID: Int
        let latE3: Int
        let lonE3: Int
        let dayStart: TimeInterval
        let dayEnd: TimeInterval
    }

    private struct UVKey: Hashable {
        let cityID: Int
        let latE3: Int
        let lonE3: Int
        let dayStart: TimeInterval
        let gridStart: TimeInterval
        let gridSize: Int
        let modelCount: Int
    }

    struct PeakUVResult {
        let peak: Double
        let time: Date
    }

    private static var days: [DayKey: SolarDay] = [:]
    private static var curves: [CurveKey: [Double]] = [:]
    private static var peaks: [UVKey: PeakUVResult] = [:]

    private static func quantize(_ value: Double) -> Int {
        guard value.isFinite else { return 0 }
        return Int((value * 1000).rounded())
    }

    /// Reuses cached per-day sunrise/sunset/twilight bisections while updating instant-specific elevation & countdowns.
    static func solarDay(
        cityID: Int,
        at reference: Date,
        latitude: Double,
        longitude: Double,
        timeZone: TimeZone
    ) -> SolarDay {
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = timeZone
        let dayStart = calendar.startOfDay(for: reference)
        let key = DayKey(
            cityID: cityID,
            latE3: quantize(latitude),
            lonE3: quantize(longitude),
            dayStart: dayStart.timeIntervalSince1970,
            tzID: timeZone.identifier
        )
        let base: SolarDay
        if let cached = days[key] {
            base = cached
        } else {
            let computed = Solar.day(at: reference, latitude: latitude, longitude: longitude, timeZone: timeZone)
            if days.count >= 16 { days.removeAll() }
            days[key] = computed
            return computed
        }
        let currentElevation = Solar.elevation(at: reference, latitude: latitude, longitude: longitude)
        let daySpan = max(base.dayEnd.timeIntervalSince(base.dayStart), 60)
        let remainingSeconds: TimeInterval = {
            if base.isPolarDay {
                return min(max(base.dayEnd.timeIntervalSince(reference), 0), daySpan)
            }
            if base.isPolarNight { return 0 }
            if let sunrise = base.sunrise, let sunset = base.sunset {
                if sunrise <= sunset {
                    if reference >= sunrise && reference <= sunset {
                        return max(sunset.timeIntervalSince(reference), 0)
                    }
                    return 0
                } else {
                    // Sunlit interval wraps across midnight; fall back to exact computation.
                    return Double(Solar.day(at: reference, latitude: latitude, longitude: longitude, timeZone: timeZone).remainingDaylightMinutes) * 60
                }
            } else if base.sunrise != nil || base.sunset != nil {
                // Polar transition day with a single sunrise or sunset crossing; fall back to exact computation.
                return Double(Solar.day(at: reference, latitude: latitude, longitude: longitude, timeZone: timeZone).remainingDaylightMinutes) * 60
            }
            return 0
        }()
        let minutesUntilSunrise: Int? = {
            guard currentElevation <= Solar.daylightHorizonDegrees, !base.isPolarNight,
                  let sunrise = base.sunrise, sunrise > reference else { return nil }
            return max(Int((sunrise.timeIntervalSince(reference) / 60).rounded()), 1)
        }()
        return SolarDay(
            dayStart: base.dayStart,
            dayEnd: base.dayEnd,
            reference: reference,
            sunrise: base.sunrise,
            solarNoon: base.solarNoon,
            sunset: base.sunset,
            daylightMinutes: base.daylightMinutes,
            remainingDaylightMinutes: max(Int((remainingSeconds / 60).rounded()), 0),
            minutesUntilSunrise: minutesUntilSunrise,
            currentElevation: currentElevation,
            maxElevation: base.maxElevation,
            isPolarDay: base.isPolarDay,
            isPolarNight: base.isPolarNight,
            morningBlueStart: base.morningBlueStart,
            morningGoldenEnd: base.morningGoldenEnd,
            eveningGoldenStart: base.eveningGoldenStart,
            eveningBlueEnd: base.eveningBlueEnd
        )
    }

    static func curve(
        cityID: Int,
        dayStart: Date,
        dayEnd: Date,
        latitude: Double,
        longitude: Double
    ) -> [Double] {
        let key = CurveKey(
            cityID: cityID,
            latE3: quantize(latitude),
            lonE3: quantize(longitude),
            dayStart: dayStart.timeIntervalSince1970,
            dayEnd: dayEnd.timeIntervalSince1970
        )
        if let cached = curves[key] { return cached }
        let computed = Solar.elevationCurve(start: dayStart, end: dayEnd, latitude: latitude, longitude: longitude, count: 49)
        if curves.count >= 16 { curves.removeAll() }
        curves[key] = computed
        return computed
    }

    static func peakUV(
        cityID: Int,
        dayStart: Date,
        dayEnd: Date,
        source: Comparison,
        latitude: Double,
        longitude: Double
    ) -> PeakUVResult? {
        let key = UVKey(
            cityID: cityID,
            latE3: quantize(latitude),
            lonE3: quantize(longitude),
            dayStart: dayStart.timeIntervalSince1970,
            gridStart: source.grid.start.timeIntervalSince1970,
            gridSize: source.grid.size,
            modelCount: source.modelIDs.count
        )
        if let cached = peaks[key] { return cached }
        var peak: Double?
        var peakTime: Date?
        for i in source.grid.indices {
            let t = source.grid.time(at: i)
            guard t >= dayStart, t < dayEnd else { continue }
            let c = source.consensus[i]
            let elev = Solar.elevation(at: t, latitude: latitude, longitude: longitude)
            let isUp = elev > Solar.daylightHorizonDegrees
            let u = c.uvIndex.map { isUp ? $0 : 0.0 } ?? Solar.estimateUVIndex(
                elevation: elev,
                cloudCover: c[.clouds]?.median
            )
            if peak == nil || u > peak! {
                peak = u
                peakTime = t
            }
        }
        if let peak, let peakTime {
            let result = PeakUVResult(peak: peak, time: peakTime)
            if peaks.count >= 16 { peaks.removeAll() }
            peaks[key] = result
            return result
        }
        return nil
    }
}

// MARK: - Custom Canvas Solar Daylight Arc

private struct SolarDaylightArcView: View {
    let solarDay: SolarDay
    let moonPhase: MoonPhase
    let elevationCurve: [Double]
    let labels: TimeLabels
    let comparison: Comparison
    @ObservedObject var scrubber: Scrubber
    let isInspecting: Bool
    let contrast: ColorSchemeContrast

    @Environment(\.colorScheme) private var scheme
    @Environment(\.layoutDirection) private var layoutDirection
    @FocusState private var isArcFocused: Bool
    @State private var isDragging = false
    @State private var dragStartHour: Int?
    @State private var didDragAcrossHours = false

    private static let arcPadX: CGFloat = 6

    private var sunColor: Color {
        scheme == .dark ? Color(hex: 0xF5BE41) : Color(hex: 0xD98B00)
    }

    private var goldenColor: Color {
        scheme == .dark ? Color(hex: 0xFFB240) : Color(hex: 0xD47B00)
    }

    private var blueHourColor: Color {
        scheme == .dark ? Color(hex: 0x7B9BFF) : Color(hex: 0x3E63D6)
    }

    private var moonLitColor: Color {
        scheme == .dark ? Color(hex: 0xE6ECF5) : Color(hex: 0x2D3748)
    }

    private var secondaryInk: Color {
        contrast == .increased ? Color.primary.opacity(0.80) : Color.secondary
    }

    var body: some View {
        let sunriseText = solarDay.sunrise.map(labels.time)
            ?? (solarDay.isPolarDay ? "All day" : "–")
        let sunsetText = solarDay.sunset.map(labels.time)
            ?? (solarDay.isPolarDay ? "All day" : "–")
        let daylightTitle: String = {
            if solarDay.isPolarDay { return "Midnight sun" }
            if solarDay.isPolarNight { return "Polar night" }
            return UnitFormatter.duration(minutes: solarDay.daylightMinutes)
        }()
        let daylightSub: String = {
            if solarDay.isPolarDay { return "24\u{00A0}h daylight" }
            if solarDay.isPolarNight { return "Sun below horizon" }
            if solarDay.activeLightPhase == .goldenHour { return "Golden hour now" }
            if solarDay.activeLightPhase == .blueHour { return "Blue hour now" }
            if solarDay.remainingDaylightMinutes > 0 {
                return "\(UnitFormatter.duration(minutes: solarDay.remainingDaylightMinutes)) left"
            }
            if let mins = solarDay.minutesUntilSunrise {
                return "Rise in \(UnitFormatter.duration(minutes: mins))"
            }
            return "After sunset"
        }()

        let beforeNoon = solarDay.solarNoon.map { solarDay.reference < $0 } ?? false
        let activeGolden = beforeNoon
            ? (solarDay.morningGoldenRange ?? solarDay.eveningGoldenRange)
            : (solarDay.eveningGoldenRange ?? solarDay.morningGoldenRange)
        let activeBlue = beforeNoon
            ? (solarDay.morningBlueRange ?? solarDay.eveningBlueRange)
            : (solarDay.eveningBlueRange ?? solarDay.morningBlueRange)
        let goldenText = activeGolden.map { "\(labels.time($0.start))–\(labels.time($0.end))" }
        let blueText = activeBlue.map { "\(labels.time($0.start))–\(labels.time($0.end))" }

        let a11ySummary: String = {
            var parts = ["Solar daylight arc. Sunrise \(sunriseText), sunset \(sunsetText), \(daylightTitle), \(daylightSub)"]
            if let goldenText { parts.append("Golden hour \(goldenText)") }
            if let blueText { parts.append("Blue hour \(blueText)") }
            parts.append("Moon phase \(moonPhase.kind.label), \(moonPhase.illuminationPct)% illuminated")
            return parts.joined(separator: ". ")
        }()

        VStack(spacing: 6) {
            GeometryReader { proxy in
                Canvas { context, size in
                    drawSolarArc(&context, size: size)
                }
                .contentShape(Rectangle())
                .onContinuousHover { phase in
                    switch phase {
                    case let .active(location):
                        hover(hour(at: location.x, width: proxy.size.width))
                    case .ended:
                        if !isDragging {
                            hover(nil)
                        }
                    }
                }
                .gesture(
                    DragGesture(minimumDistance: 0)
                        .onChanged { value in
                            guard let target = hour(at: value.location.x, width: proxy.size.width) else { return }
                            if !isDragging {
                                isDragging = true
                                dragStartHour = target
                                didDragAcrossHours = false
                            } else if dragStartHour != target {
                                didDragAcrossHours = true
                            }
                            if abs(value.translation.width) >= 4 || abs(value.translation.height) >= 4 {
                                didDragAcrossHours = true
                            }
                            hover(target)
                        }
                        .onEnded { value in
                            let wasDrag = didDragAcrossHours
                                || abs(value.translation.width) >= 4
                                || abs(value.translation.height) >= 4
                            isDragging = false
                            dragStartHour = nil
                            didDragAcrossHours = false
                            guard let target = hour(at: value.location.x, width: proxy.size.width) else {
                                hover(nil)
                                return
                            }
                            scrubber.isHoveringMatrix = false
                            if !wasDrag && scrubber.pinned == target {
                                scrubber.pinned = nil
                                scrubber.hovered = nil
                            } else {
                                scrubber.pinned = target
                                scrubber.hovered = nil
                            }
                        }
                )
            }
            .frame(height: 62)

            HStack(alignment: .top) {
                VStack(alignment: .leading, spacing: 1) {
                    Text("Sunrise")
                        .font(.system(size: 9.5))
                        .foregroundStyle(secondaryInk)
                    Text(sunriseText)
                        .font(.system(size: 11.5, weight: .semibold))
                        .monospacedDigit()
                }
                Spacer(minLength: 4)
                VStack(alignment: .center, spacing: 1) {
                    Text(daylightTitle)
                        .font(.system(size: 11.5, weight: .semibold))
                        .monospacedDigit()
                    Text(daylightSub)
                        .font(.system(size: 9.5))
                        .monospacedDigit()
                        .foregroundStyle(secondaryInk)
                }
                Spacer(minLength: 4)
                VStack(alignment: .trailing, spacing: 1) {
                    Text("Sunset")
                        .font(.system(size: 9.5))
                        .foregroundStyle(secondaryInk)
                    Text(sunsetText)
                        .font(.system(size: 11.5, weight: .semibold))
                        .monospacedDigit()
                }
            }

            // Compact Golden / Blue Hour + Offline Moon Phase row
            HStack(alignment: .center, spacing: 8) {
                VStack(alignment: .leading, spacing: 2) {
                    if let goldenText {
                        HStack(spacing: 4) {
                            Circle()
                                .fill(goldenColor)
                                .frame(width: 5, height: 5)
                            Text("Golden \(goldenText)")
                                .font(.system(size: 9.5, weight: solarDay.activeLightPhase == .goldenHour ? .semibold : .regular))
                                .monospacedDigit()
                                .foregroundStyle(solarDay.activeLightPhase == .goldenHour ? Color.primary : secondaryInk)
                                .lineLimit(1)
                                .minimumScaleFactor(0.85)
                        }
                    }
                    if let blueText {
                        HStack(spacing: 4) {
                            Circle()
                                .fill(blueHourColor)
                                .frame(width: 5, height: 5)
                            Text("Blue \(blueText)")
                                .font(.system(size: 9.5, weight: solarDay.activeLightPhase == .blueHour ? .semibold : .regular))
                                .monospacedDigit()
                                .foregroundStyle(solarDay.activeLightPhase == .blueHour ? Color.primary : secondaryInk)
                                .lineLimit(1)
                                .minimumScaleFactor(0.85)
                        }
                    }
                }

                Spacer(minLength: 6)

                HStack(spacing: 5.5) {
                    MoonPhaseCanvas(
                        phaseFraction: moonPhase.phaseFraction,
                        litColor: moonLitColor,
                        ringColor: secondaryInk
                    )
                    .frame(width: 13.5, height: 13.5)

                    VStack(alignment: .trailing, spacing: 1) {
                        Text(moonPhase.kind.label)
                            .font(.system(size: 9.5, weight: .medium))
                            .foregroundStyle(.primary)
                            .lineLimit(1)
                        Text("\(moonPhase.illuminationPct)% lit")
                            .font(.system(size: 9))
                            .monospacedDigit()
                            .foregroundStyle(secondaryInk)
                            .lineLimit(1)
                    }
                }
            }
            .padding(.top, 1)
        }
        .focusable(true)
        .focused($isArcFocused)
        .keyboardFocusRing(
            cornerRadius: Theme.controlRadius + 1,
            inset: -4,
            isFocusedOverride: isArcFocused,
            demoTarget: .solarArc
        )
        .onMoveCommand { direction in
            switch direction {
            case .left:
                stepHour(by: layoutDirection == .rightToLeft ? 1 : -1)
            case .right:
                stepHour(by: layoutDirection == .rightToLeft ? -1 : 1)
            default:
                break
            }
        }
        .onExitCommand {
            scrubber.hovered = nil
            scrubber.pinned = nil
        }
        .accessibilityElement(children: .combine)
        .accessibilityLabel(a11ySummary)
        .accessibilityValue(scrubAccessibilityValue)
        .accessibilityHint("Hover, drag, or use left and right arrow keys to inspect hour by hour")
        .accessibilityAdjustableAction { direction in
            stepHour(by: direction == .increment ? 1 : -1)
        }
        .accessibilityAction(named: Text("Next solar hour")) {
            stepHour(by: 1)
        }
        .accessibilityAction(named: Text("Previous solar hour")) {
            stepHour(by: -1)
        }
    }

    private var scrubAccessibilityValue: String {
        let count = comparison.grid.size
        guard count > 0 else { return "" }
        let idx = min(max(scrubber.hour ?? 0, 0), count - 1)
        let when = labels.dayTime(comparison.grid.time(at: idx))
        let phase = solarDay.activeLightPhase?.label ?? (solarDay.isDaylight ? "Daylight" : "Night")
        return "\(when), \(phase)"
    }

    private func hour(at x: CGFloat, width: CGFloat) -> Int? {
        let plotW = max(width - Self.arcPadX * 2, 1)
        let fraction = Double((x - Self.arcPadX) / plotW)
        return Solar.hourIndex(
            forFraction: fraction,
            dayStart: solarDay.dayStart,
            dayEnd: solarDay.dayEnd,
            grid: comparison.grid,
            isRTL: layoutDirection == .rightToLeft
        )
    }

    private func hover(_ hour: Int?) {
        if hour != nil && scrubber.isHoveringMatrix {
            scrubber.isHoveringMatrix = false
        }
        if scrubber.hovered != hour {
            scrubber.hovered = hour
        }
    }

    private func stepHour(by delta: Int) {
        let count = comparison.grid.size
        guard count > 0 else { return }
        let maxHour = count - 1
        let current = scrubber.hour ?? (delta > 0 ? -1 : maxHour + 1)
        let next = min(max(current + delta, 0), maxHour)
        scrubber.isHoveringMatrix = false
        scrubber.pinned = next
        scrubber.hovered = nil
    }

    private func drawSolarArc(_ context: inout GraphicsContext, size: CGSize) {
        guard size.width > 4, size.height > 4, elevationCurve.count >= 2 else { return }

        let padX: CGFloat = 6
        let padTop: CGFloat = 8
        let padBottom: CGFloat = 8
        let plotW = max(size.width - padX * 2, 1)
        let plotH = max(size.height - padTop - padBottom, 1)

        let minElev = min(elevationCurve.min() ?? -12, -12)
        let maxElev = max(elevationCurve.max() ?? 12, 12)
        let horizonFrac: CGFloat = solarDay.isPolarDay ? 0.84 : (solarDay.isPolarNight ? 0.22 : 0.62)
        let horizonY = padTop + plotH * horizonFrac
        let aboveSpan = max(maxElev - Solar.daylightHorizonDegrees, 8)
        let belowSpan = max(Solar.daylightHorizonDegrees - minElev, 8)

        func xFor(_ frac: Double) -> CGFloat {
            let clamped = CGFloat(min(max(frac, 0), 1))
            let oriented = layoutDirection == .rightToLeft ? (1 - clamped) : clamped
            return padX + plotW * oriented
        }
        func yFor(_ elev: Double) -> CGFloat {
            if elev >= Solar.daylightHorizonDegrees {
                let t = CGFloat(min(max((elev - Solar.daylightHorizonDegrees) / aboveSpan, 0), 1))
                return horizonY - (horizonY - padTop) * t
            } else {
                let t = CGFloat(min(max((Solar.daylightHorizonDegrees - elev) / belowSpan, 0), 1))
                return horizonY + (padTop + plotH - horizonY) * t
            }
        }

        // Horizon hairline
        var horizon = Path()
        horizon.move(to: CGPoint(x: padX, y: horizonY))
        horizon.addLine(to: CGPoint(x: size.width - padX, y: horizonY))
        context.stroke(horizon, with: .color(.primary.opacity(0.22)), lineWidth: 0.75)

        var dayPath = Path()
        var dayFill = Path()
        var nightPath = Path()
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
                    dayPath.move(to: CGPoint(x: x, y: y))
                    dayFill.move(to: CGPoint(x: x, y: horizonY))
                    dayFill.addLine(to: CGPoint(x: x, y: y))
                    dayStartX = x
                    inDay = true
                } else {
                    dayPath.addLine(to: CGPoint(x: x, y: y))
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
                    nightPath.move(to: CGPoint(x: x, y: y))
                    inNight = true
                } else {
                    nightPath.addLine(to: CGPoint(x: x, y: y))
                }
            }
        }
        if inDay {
            dayFill.addLine(to: CGPoint(x: lastDayX, y: horizonY))
            dayFill.addLine(to: CGPoint(x: dayStartX, y: horizonY))
            dayFill.closeSubpath()
        }

        if !solarDay.isPolarNight {
            context.fill(
                dayFill,
                with: .linearGradient(
                    Gradient(colors: [
                        sunColor.opacity(scheme == .dark ? 0.26 : 0.20),
                        sunColor.opacity(0.02),
                    ]),
                    startPoint: CGPoint(x: 0, y: padTop),
                    endPoint: CGPoint(x: 0, y: horizonY)
                )
            )
        }

        context.stroke(
            nightPath,
            with: .color(.primary.opacity(0.24)),
            style: StrokeStyle(lineWidth: 1.1, lineCap: .round, dash: [3.5, 3.5])
        )
        context.stroke(
            dayPath,
            with: .color(sunColor),
            style: StrokeStyle(lineWidth: 1.8, lineCap: .round, lineJoin: .round)
        )

        let daySpan = max(solarDay.dayEnd.timeIntervalSince(solarDay.dayStart), 1)

        // Subtle Blue Hour & Golden Hour horizon bands + twilight arc highlights
        let bandThickness: CGFloat = 2.6
        func drawHorizonBand(_ range: (start: Date, end: Date)?, color: Color, yOffset: CGFloat) {
            guard let range else { return }
            let x1 = xFor(range.start.timeIntervalSince(solarDay.dayStart) / daySpan)
            let x2 = xFor(range.end.timeIntervalSince(solarDay.dayStart) / daySpan)
            guard abs(x2 - x1) >= 1.2 else { return }
            var band = Path()
            band.move(to: CGPoint(x: x1, y: horizonY + yOffset))
            band.addLine(to: CGPoint(x: x2, y: horizonY + yOffset))
            context.stroke(band, with: .color(color), style: StrokeStyle(lineWidth: bandThickness, lineCap: .round))
        }

        drawHorizonBand(solarDay.morningBlueRange, color: blueHourColor.opacity(scheme == .dark ? 0.72 : 0.62), yOffset: bandThickness * 0.65)
        drawHorizonBand(solarDay.eveningBlueRange, color: blueHourColor.opacity(scheme == .dark ? 0.72 : 0.62), yOffset: bandThickness * 0.65)
        drawHorizonBand(solarDay.morningGoldenRange, color: goldenColor.opacity(scheme == .dark ? 0.85 : 0.75), yOffset: -bandThickness * 0.65)
        drawHorizonBand(solarDay.eveningGoldenRange, color: goldenColor.opacity(scheme == .dark ? 0.85 : 0.75), yOffset: -bandThickness * 0.65)

        var goldenPath = Path()
        var bluePath = Path()
        var inGolden = false
        var inBlue = false
        for (i, elev) in elevationCurve.enumerated() {
            let x = xFor(Double(i) / denom)
            let y = yFor(elev)
            if elev > Solar.daylightHorizonDegrees && elev <= Solar.goldenHourTopDegrees {
                if !inGolden { goldenPath.move(to: CGPoint(x: x, y: y)); inGolden = true } else { goldenPath.addLine(to: CGPoint(x: x, y: y)) }
            } else {
                inGolden = false
            }
            if elev >= Solar.civilTwilightDegrees && elev <= Solar.daylightHorizonDegrees {
                if !inBlue { bluePath.move(to: CGPoint(x: x, y: y)); inBlue = true } else { bluePath.addLine(to: CGPoint(x: x, y: y)) }
            } else {
                inBlue = false
            }
        }
        context.stroke(bluePath, with: .color(blueHourColor.opacity(scheme == .dark ? 0.85 : 0.75)), style: StrokeStyle(lineWidth: 1.8, lineCap: .round))
        context.stroke(goldenPath, with: .color(goldenColor), style: StrokeStyle(lineWidth: 2.1, lineCap: .round))

        if let noon = solarDay.solarNoon {
            let nx = xFor(noon.timeIntervalSince(solarDay.dayStart) / daySpan)
            let ny = yFor(solarDay.maxElevation)
            var noonLine = Path()
            noonLine.move(to: CGPoint(x: nx, y: ny + 4))
            noonLine.addLine(to: CGPoint(x: nx, y: horizonY))
            context.stroke(noonLine, with: .color(.primary.opacity(0.12)), lineWidth: 0.75)
        }

        for event in [solarDay.sunrise, solarDay.sunset].compactMap({ $0 }) {
            let ex = xFor(event.timeIntervalSince(solarDay.dayStart) / daySpan)
            var tick = Path()
            tick.move(to: CGPoint(x: ex, y: horizonY - 2.5))
            tick.addLine(to: CGPoint(x: ex, y: horizonY + 2.5))
            context.stroke(tick, with: .color(sunColor), style: StrokeStyle(lineWidth: 1.4, lineCap: .round))
        }

        // Active sun marker (+ crisp vertical hairline rule while scrubbing or inspecting)
        let cx = xFor(solarDay.dayFraction)
        let cy = yFor(solarDay.currentElevation)
        if isInspecting {
            var rule = Path()
            rule.move(to: CGPoint(x: cx, y: padTop))
            rule.addLine(to: CGPoint(x: cx, y: size.height - padBottom))
            let ruleOpacity = contrast == .increased ? 0.55 : 0.34
            let ruleWidth: CGFloat = contrast == .increased ? 1.1 : 0.9
            context.stroke(rule, with: .color(.primary.opacity(ruleOpacity)), lineWidth: ruleWidth)
        }
        if solarDay.isDaylight {
            let glow = Path(ellipseIn: CGRect(x: cx - 7.5, y: cy - 7.5, width: 15, height: 15))
            context.fill(glow, with: .color(sunColor.opacity(scheme == .dark ? 0.30 : 0.24)))
        }
        let halo = Path(ellipseIn: CGRect(x: cx - 4.5, y: cy - 4.5, width: 9, height: 9))
        context.fill(halo, with: .color(Theme.canvasHalo(scheme)))
        let dot = Path(ellipseIn: CGRect(x: cx - 3, y: cy - 3, width: 6, height: 6))
        context.fill(dot, with: .color(solarDay.isDaylight ? sunColor : .secondary))
    }
}

// MARK: - Custom Canvas Moon Phase Disc

private struct MoonPhaseCanvas: View {
    let phaseFraction: Double
    let litColor: Color
    let ringColor: Color

    var body: some View {
        Canvas { context, size in
            let r = max(min(size.width, size.height) * 0.44, 2)
            let cx = size.width * 0.5
            let cy = size.height * 0.5
            let strokeWidth = max(size.width * 0.085, 1.0)
            let circleRect = CGRect(x: cx - r, y: cy - r, width: r * 2, height: r * 2)

            let phase = positiveRemainder(phaseFraction, 1.0)
            let litFraction = min(max((1.0 - cos(phase * 2.0 * .pi)) * 0.5, 0), 1)

            context.fill(Path(ellipseIn: circleRect), with: .color(ringColor.opacity(0.20)))

            if litFraction >= 0.985 {
                context.fill(Path(ellipseIn: circleRect), with: .color(litColor))
            } else if litFraction > 0.015 {
                let waxing = phase < 0.5
                let isGibbous = litFraction > 0.5
                let termRx = r * CGFloat(abs(cos(phase * 2.0 * .pi)))
                let steps = 28

                var lune = Path()
                if waxing {
                    // Right outer semicircle: top (-pi/2) -> bottom (+pi/2)
                    lune.addArc(center: CGPoint(x: cx, y: cy), radius: r, startAngle: .degrees(-90), endAngle: .degrees(90), clockwise: false)
                    // Elliptical terminator from bottom (+pi/2) -> top (-pi/2)
                    let sign: CGFloat = isGibbous ? -1 : 1
                    for i in 1...steps {
                        let a = (.pi / 2.0) - (.pi * Double(i) / Double(steps))
                        let x = cx + sign * termRx * CGFloat(cos(a))
                        let y = cy + r * CGFloat(sin(a))
                        lune.addLine(to: CGPoint(x: x, y: y))
                    }
                } else {
                    // Left outer semicircle: bottom (+90) -> top (+270)
                    lune.addArc(center: CGPoint(x: cx, y: cy), radius: r, startAngle: .degrees(90), endAngle: .degrees(270), clockwise: false)
                    // Elliptical terminator from top (-pi/2) -> bottom (+pi/2)
                    let sign: CGFloat = isGibbous ? 1 : -1
                    for i in 1...steps {
                        let a = (-.pi / 2.0) + (.pi * Double(i) / Double(steps))
                        let x = cx + sign * termRx * CGFloat(cos(a))
                        let y = cy + r * CGFloat(sin(a))
                        lune.addLine(to: CGPoint(x: x, y: y))
                    }
                }
                lune.closeSubpath()
                context.fill(lune, with: .color(litColor))
            }

            context.stroke(Path(ellipseIn: circleRect), with: .color(ringColor.opacity(0.65)), lineWidth: strokeWidth)
        }
    }
}

// MARK: - Custom Canvas Pressure Trend Arrow & UV Bar

private struct PressureTrendArrowCanvas: View {
    let direction: PressureTrendDirection
    let color: Color

    var body: some View {
        Canvas { context, size in
            let w = size.width
            let h = size.height
            let stroke = StrokeStyle(lineWidth: max(w * 0.14, 1.4), lineCap: .round, lineJoin: .round)
            var shaft = Path()
            var head = Path()
            switch direction {
            case .rising:
                shaft.move(to: CGPoint(x: w * 0.18, y: h * 0.78))
                shaft.addLine(to: CGPoint(x: w * 0.80, y: h * 0.22))
                head.move(to: CGPoint(x: w * 0.44, y: h * 0.22))
                head.addLine(to: CGPoint(x: w * 0.80, y: h * 0.22))
                head.addLine(to: CGPoint(x: w * 0.80, y: h * 0.58))
            case .falling:
                shaft.move(to: CGPoint(x: w * 0.18, y: h * 0.22))
                shaft.addLine(to: CGPoint(x: w * 0.80, y: h * 0.78))
                head.move(to: CGPoint(x: w * 0.44, y: h * 0.78))
                head.addLine(to: CGPoint(x: w * 0.80, y: h * 0.78))
                head.addLine(to: CGPoint(x: w * 0.80, y: h * 0.42))
            case .steady:
                shaft.move(to: CGPoint(x: w * 0.16, y: h * 0.50))
                shaft.addLine(to: CGPoint(x: w * 0.82, y: h * 0.50))
                head.move(to: CGPoint(x: w * 0.58, y: h * 0.26))
                head.addLine(to: CGPoint(x: w * 0.82, y: h * 0.50))
                head.addLine(to: CGPoint(x: w * 0.58, y: h * 0.74))
            }
            context.stroke(shaft, with: .color(color), style: stroke)
            context.stroke(head, with: .color(color), style: stroke)
        }
    }
}

private struct UVScaleBarCanvas: View {
    let uv: Double
    let scheme: ColorScheme

    var body: some View {
        Canvas { context, size in
            guard size.width > 4 else { return }
            let barH: CGFloat = 3.5
            let barY = (size.height - barH) / 2
            let rect = CGRect(x: 0, y: barY, width: size.width, height: barH)
            let barPath = Path(roundedRect: rect, cornerRadius: barH / 2)

            let low = Theme.color(for: .high, scheme: scheme)
            let mod = Theme.color(for: .medium, scheme: scheme)
            let high = scheme == .dark ? Color(hex: 0xFF8148) : Color(hex: 0xEC6A2C)
            let extreme = Theme.color(for: .low, scheme: scheme)

            context.fill(
                barPath,
                with: .linearGradient(
                    Gradient(colors: [low, mod, high, extreme]),
                    startPoint: CGPoint(x: 0, y: barY),
                    endPoint: CGPoint(x: size.width, y: barY)
                )
            )

            let safeUV = uv.isFinite ? uv : 0
            let frac = CGFloat(min(max(safeUV / 11.0, 0), 1))
            let dotX = min(max(size.width * frac, 4), max(size.width - 4, 4))
            let cy = size.height / 2
            let halo = Path(ellipseIn: CGRect(x: dotX - 4, y: cy - 4, width: 8, height: 8))
            context.fill(halo, with: .color(Theme.canvasHalo(scheme)))
            let dot = Path(ellipseIn: CGRect(x: dotX - 2.6, y: cy - 2.6, width: 5.2, height: 5.2))
            let dotColor: Color = safeUV < 3 ? .primary : (safeUV < 6 ? mod : (safeUV < 8 ? high : extreme))
            context.fill(dot, with: .color(dotColor))
        }
    }
}

private struct AQIScaleBarCanvas: View {
    let fraction: Double
    let accent: Color
    let scheme: ColorScheme

    var body: some View {
        Canvas { context, size in
            guard size.width > 4 else { return }
            let barH: CGFloat = 3.5
            let barY = (size.height - barH) / 2
            let rect = CGRect(x: 0, y: barY, width: size.width, height: barH)
            let barPath = Path(roundedRect: rect, cornerRadius: barH / 2)

            let good = Theme.color(for: .high, scheme: scheme)
            let fair = Theme.color(for: .medium, scheme: scheme)
            let mod = scheme == .dark ? Color(hex: 0xFF8148) : Color(hex: 0xEC6A2C)
            let poor = Theme.color(for: .low, scheme: scheme)
            let extreme = scheme == .dark ? Color(hex: 0xB36BFF) : Color(hex: 0x7B2CBF)

            context.fill(
                barPath,
                with: .linearGradient(
                    Gradient(colors: [good, fair, mod, poor, extreme]),
                    startPoint: CGPoint(x: 0, y: barY),
                    endPoint: CGPoint(x: size.width, y: barY)
                )
            )

            let safeFrac = fraction.isFinite ? fraction : 0
            let clamped = CGFloat(min(max(safeFrac, 0), 1))
            let dotX = min(max(size.width * clamped, 4), max(size.width - 4, 4))
            let cy = size.height / 2
            let halo = Path(ellipseIn: CGRect(x: dotX - 4, y: cy - 4, width: 8, height: 8))
            context.fill(halo, with: .color(Theme.canvasHalo(scheme)))
            let dot = Path(ellipseIn: CGRect(x: dotX - 2.6, y: cy - 2.6, width: 5.2, height: 5.2))
            context.fill(dot, with: .color(accent))
        }
    }
}

// MARK: - 48h Barometric Pressure History Curve with Rapid-Drop Storm-Front Markers

private struct BarometricPressureChartView: View {
    let history: PressureHistory48h
    @ObservedObject var scrubber: Scrubber
    let formatter: UnitFormatter
    let labels: TimeLabels
    let scheme: ColorScheme
    let contrast: ColorSchemeContrast
    let onSelectHour: (Int) -> Void
    let onPinHour: (Int, Bool) -> Void

    @FocusState private var isPressureFocused: Bool
    @State private var isDragging = false
    @State private var dragStartHour: Int?
    @State private var didDragAcrossHours = false

    private static let padRight: CGFloat = 4
    private static let axisGap: CGFloat = 6

    private var lineColor: Color {
        scheme == .dark ? Color(hex: 0x5BD4DF) : Color(hex: 0x147D8B)
    }

    private static func axisLabelWidth(paddedMin: Double, paddedMax: Double, formatter: UnitFormatter) -> CGFloat {
        let maxChars = max(
            formatter.pressure(paddedMax, includeUnit: false).count,
            formatter.pressure(paddedMin, includeUnit: false).count
        )
        // 8.5pt monospaced digits (~5.5pt/char) + 6pt gap to plot, minimum 34pt (fits "29.92" inHg & "1013" hPa cleanly).
        return max(34, ceil(CGFloat(maxChars) * 6.0 + 8))
    }

    var body: some View {
        let points = history.points.filter { $0.medianHpa.isFinite && $0.minHpa.isFinite && $0.maxHpa.isFinite }
        if points.count >= 2, history.minHpa.isFinite, history.maxHpa.isFinite {
            let rawSpan = max(history.maxHpa - history.minHpa, 4.0)
            let paddedMin = floor(history.minHpa - rawSpan * 0.12)
            let paddedMax = ceil(history.maxHpa + rawSpan * 0.14)
            let axisW = Self.axisLabelWidth(paddedMin: paddedMin, paddedMax: paddedMax, formatter: formatter)
            let minText = formatter.pressure(history.minHpa, includeUnit: false)
            let maxText = formatter.pressure(history.maxHpa, includeUnit: true)
            let rangeText = UnitFormatter.nonBreakingUnits("\(minText)–\(maxText)")
            let netText = UnitFormatter.nonBreakingUnits("\(formatter.pressureDelta(history.netChangeHpa, includeUnit: true)) / 48 h")
            let netSpoken = "\(formatter.pressureDelta(history.netChangeHpa, includeUnit: false)) \(formatter.pressure.spokenName) over 48 hours"

            let spoken: String = {
                var parts = [
                    "48-hour sea-level barometric pressure ranging from \(minText) to \(formatter.pressure(history.maxHpa, includeUnit: false)) \(formatter.pressure.spokenName), net change \(netSpoken)",
                ]
                for marker in history.frontMarkers {
                    let markerLabel = formatter.pressureFrontLabel(
                        dropHpa: marker.dropHpa,
                        windowHours: marker.windowHours,
                        isSevere: marker.isSevere
                    )
                    parts.append("\(markerLabel) around \(labels.dayTime(marker.time))")
                }
                return parts.joined(separator: ". ")
            }()

            let activeIdx: Int = {
                if let h = scrubber.hour {
                    if let exact = points.firstIndex(where: { $0.hourIndex == h }) {
                        return exact
                    }
                    if let nearest = points.indices.min(by: {
                        abs(points[$0].hourIndex - h) < abs(points[$1].hourIndex - h)
                    }) {
                        return nearest
                    }
                }
                return 0
            }()
            let activePoint = points[min(max(activeIdx, 0), points.count - 1)]
            let isInspecting = scrubber.hour != nil
            let pressureA11yValue = "\(labels.dayTime(activePoint.time)), \(formatter.pressure(activePoint.medianHpa))"
            let headerTrailingText = isInspecting
                ? UnitFormatter.nonBreakingUnits("\(labels.dayTime(activePoint.time)) · \(formatter.pressure(activePoint.medianHpa))")
                : "\(rangeText) · \(netText)"
            let mutedInk: Color = contrast == .increased ? Color.primary.opacity(0.80) : Color.secondary

            VStack(alignment: .leading, spacing: 6) {
                HStack(alignment: .center, spacing: 6) {
                    Text("48\u{00A0}h pressure")
                        .textCase(.uppercase)
                        .font(.system(size: 9, weight: .semibold))
                        .tracking(0.6)
                        .foregroundStyle(mutedInk)
                        .accessibilityAddTraits(.isHeader)
                    if history.hasRapidDrop && history.frontMarkers.isEmpty {
                        Text("Storm front")
                            .font(.system(size: 9.5, weight: .medium))
                            .foregroundStyle(Theme.color(for: .low, scheme: scheme))
                    }
                    Spacer(minLength: 4)
                    Text(headerTrailingText)
                        .font(.system(size: 9.5, weight: isInspecting ? .semibold : .regular))
                        .monospacedDigit()
                        .foregroundStyle(isInspecting ? Color.primary : mutedInk)
                        .lineLimit(1)
                        .minimumScaleFactor(0.85)
                }

                GeometryReader { proxy in
                    let clampedAxisW = min(axisW, max(proxy.size.width * 0.28, 28))

                    Canvas { context, size in
                        drawPressureCurve(
                            &context,
                            size: size,
                            points: points,
                            axisLabelW: clampedAxisW,
                            paddedMin: paddedMin,
                            paddedMax: paddedMax,
                            activeIdx: activeIdx,
                            isInspecting: scrubber.hour != nil
                        )
                    }
                    .contentShape(Rectangle())
                    .onContinuousHover { phase in
                        switch phase {
                        case let .active(location):
                            hover(nearestHourIndex(
                                at: location.x,
                                width: proxy.size.width,
                                axisLabelW: clampedAxisW,
                                points: points
                            ))
                        case .ended:
                            if !isDragging {
                                hover(nil)
                            }
                        }
                    }
                    .gesture(
                        DragGesture(minimumDistance: 0)
                            .onChanged { value in
                                guard let target = nearestHourIndex(
                                    at: value.location.x,
                                    width: proxy.size.width,
                                    axisLabelW: clampedAxisW,
                                    points: points
                                ) else { return }
                                if !isDragging {
                                    isDragging = true
                                    dragStartHour = target
                                    didDragAcrossHours = false
                                } else if dragStartHour != target {
                                    didDragAcrossHours = true
                                }
                                if abs(value.translation.width) >= 4 || abs(value.translation.height) >= 4 {
                                    didDragAcrossHours = true
                                }
                                hover(target)
                            }
                            .onEnded { value in
                                let wasDrag = didDragAcrossHours
                                    || abs(value.translation.width) >= 4
                                    || abs(value.translation.height) >= 4
                                isDragging = false
                                dragStartHour = nil
                                didDragAcrossHours = false
                                guard let target = nearestHourIndex(
                                    at: value.location.x,
                                    width: proxy.size.width,
                                    axisLabelW: clampedAxisW,
                                    points: points
                                ) else {
                                    hover(nil)
                                    return
                                }
                                onPinHour(target, !wasDrag)
                            }
                    )
                }
                .environment(\.layoutDirection, .leftToRight)
                .frame(height: 80)
                .focusable(true)
                .focused($isPressureFocused)
                .keyboardFocusRing(
                    cornerRadius: Theme.controlRadius + 1,
                    inset: -4,
                    isFocusedOverride: isPressureFocused,
                    demoTarget: .pressureChart
                )
                .onMoveCommand { direction in
                    switch direction {
                    case .left:
                        stepPressurePoint(in: points, by: -1)
                    case .right:
                        stepPressurePoint(in: points, by: 1)
                    default:
                        break
                    }
                }
                .onExitCommand {
                    scrubber.hovered = nil
                    scrubber.pinned = nil
                }
                .accessibilityElement(children: .ignore)
                .accessibilityLabel(spoken)
                .accessibilityValue(pressureA11yValue)
                .accessibilityHint("Hover, drag, or use left and right arrow keys to inspect pressure hour by hour")
                .accessibilityAdjustableAction { direction in
                    stepPressurePoint(in: points, by: direction == .increment ? 1 : -1)
                }

                if !history.frontMarkers.isEmpty {
                    VStack(alignment: .leading, spacing: 4) {
                        ForEach(history.frontMarkers, id: \.hourIndex) { marker in
                            let tint = marker.isSevere
                                ? Theme.color(for: .low, scheme: scheme)
                                : Theme.color(for: .medium, scheme: scheme)
                            let markerLabel = formatter.pressureFrontLabel(
                                dropHpa: marker.dropHpa,
                                windowHours: marker.windowHours,
                                isSevere: marker.isSevere
                            )
                            Button {
                                onSelectHour(marker.hourIndex)
                            } label: {
                                HStack(spacing: 5) {
                                    PressureTrendArrowCanvas(direction: .falling, color: tint)
                                        .frame(width: 10, height: 10)
                                        .accessibilityHidden(true)
                                    Text(UnitFormatter.nonBreakingUnits("\(markerLabel) · \(labels.dayTime(marker.time))"))
                                        .font(.system(size: 10, weight: .medium))
                                        .monospacedDigit()
                                        .foregroundStyle(tint)
                                        .lineLimit(1)
                                        .minimumScaleFactor(0.85)
                                }
                                .padding(.vertical, 1.5)
                                .contentShape(Rectangle())
                            }
                            .buttonStyle(.plain)
                            .keyboardFocusRing(cornerRadius: 4)
                            .help("Jump to \(labels.dayTime(marker.time)) in the forecast chart")
                            .accessibilityLabel("\(markerLabel) around \(labels.dayTime(marker.time))")
                            .accessibilityHint("Click to jump to this hour in the forecast chart")
                        }
                    }
                }
            }
        }
    }

    private func hover(_ hour: Int?) {
        if hour != nil && scrubber.isHoveringMatrix {
            scrubber.isHoveringMatrix = false
        }
        if scrubber.hovered != hour {
            scrubber.hovered = hour
        }
    }

    private func nearestHourIndex(
        at x: CGFloat,
        width: CGFloat,
        axisLabelW: CGFloat,
        points: [PressureHistoryPoint]
    ) -> Int? {
        guard let first = points.first, let last = points.last else { return nil }
        let plotLeft = axisLabelW + Self.axisGap
        let plotW = max(width - plotLeft - Self.padRight, 10)
        let frac = min(max((x - plotLeft) / plotW, 0), 1)
        let hourSpan = max(last.hourIndex - first.hourIndex, 1)
        let targetHour = Double(first.hourIndex) + Double(frac) * Double(hourSpan)
        return points.min(by: {
            abs(Double($0.hourIndex) - targetHour) < abs(Double($1.hourIndex) - targetHour)
        })?.hourIndex
    }

    private func stepPressurePoint(in points: [PressureHistoryPoint], by delta: Int) {
        guard !points.isEmpty else { return }
        let lastIdx = points.count - 1
        let currentIdx: Int = {
            guard let h = scrubber.hour else {
                return delta > 0 ? -1 : lastIdx + 1
            }
            if let exact = points.firstIndex(where: { $0.hourIndex == h }) {
                return exact
            }
            return points.indices.min(by: {
                abs(points[$0].hourIndex - h) < abs(points[$1].hourIndex - h)
            }) ?? 0
        }()
        let nextIdx = min(max(currentIdx + delta, 0), lastIdx)
        onPinHour(points[nextIdx].hourIndex, false)
    }

    private func drawPressureCurve(
        _ context: inout GraphicsContext,
        size: CGSize,
        points: [PressureHistoryPoint],
        axisLabelW: CGFloat,
        paddedMin: Double,
        paddedMax: Double,
        activeIdx: Int,
        isInspecting: Bool
    ) {
        guard size.width > 24, size.height > 24, points.count >= 2 else { return }

        let padRight = Self.padRight
        let padTop: CGFloat = 7
        let axisBottomH: CGFloat = 13
        let plotLeft = axisLabelW + Self.axisGap
        let plotW = max(size.width - plotLeft - padRight, 10)
        let plotBottom = max(size.height - axisBottomH, padTop + 12)
        let plotH = max(plotBottom - padTop, 12)

        let span = max(paddedMax - paddedMin, 2.0)
        let n = points.count
        let firstHour = points[0].hourIndex
        let hourSpan = max(points[n - 1].hourIndex - firstHour, 1)

        func xFor(_ idx: Int) -> CGFloat {
            plotLeft + plotW * CGFloat(points[idx].hourIndex - firstHour) / CGFloat(hourSpan)
        }
        func yFor(_ hpa: Double) -> CGFloat {
            let safe = hpa.isFinite ? hpa : paddedMin
            let frac = CGFloat(min(max((safe - paddedMin) / span, 0), 1))
            return plotBottom - frac * plotH
        }

        // Partition into contiguous hourly runs so missing interior hours break paths cleanly instead of bridging.
        var runs: [Range<Int>] = []
        var runStart = 0
        for i in 1..<n {
            if points[i].hourIndex - points[i - 1].hourIndex > 1 {
                runs.append(runStart..<i)
                runStart = i
            }
        }
        runs.append(runStart..<n)

        // Subtle top & bottom hairlines
        var borders = Path()
        borders.move(to: CGPoint(x: plotLeft, y: padTop))
        borders.addLine(to: CGPoint(x: size.width - padRight, y: padTop))
        borders.move(to: CGPoint(x: plotLeft, y: plotBottom))
        borders.addLine(to: CGPoint(x: size.width - padRight, y: plotBottom))
        context.stroke(borders, with: .color(.primary.opacity(0.10)), lineWidth: 0.5)

        let axisInk: Color = contrast == .increased ? Color.primary.opacity(0.80) : .secondary

        // 1013.25 hPa (29.92 inHg / 760 mmHg) standard sea-level atmosphere reference line
        if 1013.25 > paddedMin + 0.8, 1013.25 < paddedMax - 0.8 {
            let refY = yFor(1013.25)
            var refLine = Path()
            refLine.move(to: CGPoint(x: plotLeft, y: refY))
            refLine.addLine(to: CGPoint(x: size.width - padRight, y: refY))
            context.stroke(refLine, with: .color(.primary.opacity(0.24)), style: StrokeStyle(lineWidth: 0.75, dash: [3.5, 3.5]))
            let refText = context.resolve(Text(verbatim: formatter.pressure.standardAtmosphereLabel).font(.system(size: 8.5)).monospacedDigit().styled(axisInk))
            let refW = refText.measure(in: CGSize(width: 120, height: 20)).width
            if refW <= plotW - 6 {
                context.draw(refText, at: CGPoint(x: size.width - padRight, y: max(refY - 2, padTop + 8)), anchor: .bottomTrailing)
            }
        }

        // Multi-model pressure spread band (broken cleanly across missing hours)
        if history.hasEnvelopeSpread {
            for run in runs where run.count >= 2 {
                var band = Path()
                for i in run {
                    let p = CGPoint(x: xFor(i), y: yFor(points[i].maxHpa))
                    if i == run.lowerBound { band.move(to: p) } else { band.addLine(to: p) }
                }
                for i in run.reversed() {
                    band.addLine(to: CGPoint(x: xFor(i), y: yFor(points[i].minHpa)))
                }
                band.closeSubpath()
                context.fill(band, with: .color(lineColor.opacity(scheme == .dark ? 0.16 : 0.12)))
            }
        }

        // Consensus curve + subtle fill (broken cleanly across missing hours)
        let fillGradient = GraphicsContext.Shading.linearGradient(
            Gradient(colors: [
                lineColor.opacity(scheme == .dark ? 0.20 : 0.14),
                lineColor.opacity(0.01),
            ]),
            startPoint: CGPoint(x: 0, y: padTop),
            endPoint: CGPoint(x: 0, y: plotBottom)
        )
        for run in runs {
            if run.count == 1 {
                let p = CGPoint(x: xFor(run.lowerBound), y: yFor(points[run.lowerBound].medianHpa))
                context.fill(Path(ellipseIn: CGRect(x: p.x - 1.8, y: p.y - 1.8, width: 3.6, height: 3.6)), with: .color(lineColor))
                continue
            }
            var line = Path()
            var fill = Path()
            for i in run {
                let p = CGPoint(x: xFor(i), y: yFor(points[i].medianHpa))
                if i == run.lowerBound {
                    line.move(to: p)
                    fill.move(to: CGPoint(x: p.x, y: plotBottom))
                    fill.addLine(to: p)
                } else {
                    line.addLine(to: p)
                    fill.addLine(to: p)
                }
            }
            fill.addLine(to: CGPoint(x: xFor(run.upperBound - 1), y: plotBottom))
            fill.closeSubpath()
            context.fill(fill, with: fillGradient)
            context.stroke(line, with: .color(lineColor), style: StrokeStyle(lineWidth: 1.8, lineCap: .round, lineJoin: .round))
        }

        // Rapid-drop storm-front markers
        for marker in history.frontMarkers {
            guard let idx = points.firstIndex(where: { $0.hourIndex == marker.hourIndex }) else { continue }
            let mx = xFor(idx)
            let my = yFor(marker.pressureHpa)
            let markerColor = marker.isSevere
                ? Theme.color(for: .low, scheme: scheme)
                : Theme.color(for: .medium, scheme: scheme)

            var dash = Path()
            dash.move(to: CGPoint(x: mx, y: padTop))
            dash.addLine(to: CGPoint(x: mx, y: plotBottom))
            context.stroke(dash, with: .color(markerColor.opacity(0.75)), style: StrokeStyle(lineWidth: 1, dash: [3, 3]))

            var tri = Path()
            let s: CGFloat = 3.6
            tri.move(to: CGPoint(x: mx - s, y: padTop + 1))
            tri.addLine(to: CGPoint(x: mx + s, y: padTop + 1))
            tri.addLine(to: CGPoint(x: mx, y: padTop + 1 + s * 1.25))
            tri.closeSubpath()
            context.fill(tri, with: .color(markerColor))

            context.fill(Path(ellipseIn: CGRect(x: mx - 3.8, y: my - 3.8, width: 7.6, height: 7.6)), with: .color(Theme.canvasHalo(scheme)))
            context.fill(Path(ellipseIn: CGRect(x: mx - 2.4, y: my - 2.4, width: 4.8, height: 4.8)), with: .color(markerColor))
        }

        // Active / scrubbed hour marker
        let clampedActive = min(max(activeIdx, 0), n - 1)
        let ax = xFor(clampedActive)
        let ay = yFor(points[clampedActive].medianHpa)
        var guide = Path()
        guide.move(to: CGPoint(x: ax, y: padTop))
        guide.addLine(to: CGPoint(x: ax, y: plotBottom))
        let guideOpacity: Double = {
            if isInspecting {
                return contrast == .increased ? 0.58 : 0.42
            }
            return contrast == .increased ? 0.36 : 0.26
        }()
        context.stroke(guide, with: .color(.primary.opacity(guideOpacity)), lineWidth: contrast == .increased ? 1.1 : 0.9)
        context.fill(Path(ellipseIn: CGRect(x: ax - 4.2, y: ay - 4.2, width: 8.4, height: 8.4)), with: .color(Theme.canvasHalo(scheme)))
        context.fill(Path(ellipseIn: CGRect(x: ax - 2.6, y: ay - 2.6, width: 5.2, height: 5.2)), with: .color(.primary))

        // Y-axis labels in active pressure unit (no locale thousands separator)
        let topText = context.resolve(Text(verbatim: formatter.pressure(paddedMax, includeUnit: false)).font(.system(size: 8.5)).monospacedDigit().styled(axisInk))
        let botText = context.resolve(Text(verbatim: formatter.pressure(paddedMin, includeUnit: false)).font(.system(size: 8.5)).monospacedDigit().styled(axisInk))
        context.draw(topText, at: CGPoint(x: axisLabelW - 2, y: padTop), anchor: .topTrailing)
        context.draw(botText, at: CGPoint(x: axisLabelW - 2, y: plotBottom), anchor: .bottomTrailing)

        // X-axis ticks (collision-checked so narrow widths and 12h labels never overlap)
        let last = n - 1
        let ticks = Array(Set([0, last / 3, (last * 2) / 3, last])).sorted()
        let tickY = plotBottom + 2
        var occupiedX: [ClosedRange<CGFloat>] = []
        for idx in ticks {
            let label = idx == 0 ? "Now" : labels.dayTime(points[idx].time)
            let resolved = context.resolve(Text(label).font(.system(size: 8.5)).monospacedDigit().styled(axisInk))
            let labelW = resolved.measure(in: CGSize(width: 140, height: 20)).width
            let targetCenter: CGFloat = idx == 0 ? (plotLeft + labelW / 2) : (idx == last ? (size.width - padRight - labelW / 2) : xFor(idx))
            let leading = CGFloat(ChartLayout.clampedLabelX(
                centerX: Double(targetCenter),
                labelWidth: Double(labelW),
                minX: Double(plotLeft),
                maxX: Double(size.width - padRight)
            ))
            let range = (leading - 3)...(leading + labelW + 3)
            guard !occupiedX.contains(where: { $0.overlaps(range) }) else { continue }
            occupiedX.append(range)
            context.draw(resolved, at: CGPoint(x: leading, y: tickY), anchor: .topLeading)
        }
    }
}
