// SPDX-License-Identifier: LGPL-3.0-only
import Foundation

/// User-configurable alert thresholds and quiet-hours window shared across Android and macOS.
struct AlertSettings: Equatable, Sendable {
    var divergenceAlertsEnabled = false
    var divergenceStrictMode = false
    var rainStartingAlertsEnabled = true
    var severeWeatherAlertsEnabled = true
    var rainThresholdMm = 3.0
    var tempSpreadThresholdC = 5.0
    var quietHoursEnabled = true
    var quietHoursStartHour = 22
    var quietHoursEndHour = 7

    static let rainThresholdsMm: [Double] = [2.0, 3.0, 6.0, 10.0]
    static let tempSpreadThresholdsC: [Double] = [3.0, 5.0, 7.0, 10.0]
}

/// Clean menu presets for quiet hours on macOS.
enum QuietHoursPreset: String, CaseIterable, Sendable {
    case off
    case night21To07
    case night22To07
    case night23To07
    case night22To08
    case night23To08

    var window: (start: Int, end: Int)? {
        switch self {
        case .off: return nil
        case .night21To07: return (21, 7)
        case .night22To07: return (22, 7)
        case .night23To07: return (23, 7)
        case .night22To08: return (22, 8)
        case .night23To08: return (23, 8)
        }
    }

    var title: String {
        switch self {
        case .off: return "Off"
        case .night21To07: return "21:00 – 07:00"
        case .night22To07: return "22:00 – 07:00"
        case .night23To07: return "23:00 – 07:00"
        case .night22To08: return "22:00 – 08:00"
        case .night23To08: return "23:00 – 08:00"
        }
    }

    static func matching(enabled: Bool, startHour: Int, endHour: Int) -> QuietHoursPreset {
        guard enabled else { return .off }
        for preset in allCases where preset != .off {
            if let w = preset.window, w.start == startHour, w.end == endHour {
                return preset
            }
        }
        return .night22To07
    }
}

/// Concrete notification payload ready to present via `UNUserNotificationCenter`.
struct AlertNotification: Equatable, Sendable {
    enum Kind: String, Equatable, Sendable {
        case severeWeather
        case rainStarting
        case divergence
    }

    let kind: Kind
    let title: String
    let body: String
    let fingerprint: String
    let cooldown: TimeInterval
}

/// Pure, stateless divergence and rain-starting notification evaluator.
/// Rules and thresholds match Skysplit for Android (`ConsensusEngine.detectDivergenceAlert`,
/// `ConsensusEngine.detectRainStartingAlert`, and `ConsensusEngine.isInQuietHours`).
enum AlertEngine {
    static let lookaheadHours = 36
    static let rainWindowHours = 3
    static let dryThresholdMm = 0.2
    static let gustToleranceHours = 2
    static let calmGustsMs = 25.0 / 3.6

    static let severeAlertCooldown: TimeInterval = 4 * 3600
    static let rainAlertCooldown: TimeInterval = 2 * 3600
    static let divergenceAlertCooldown: TimeInterval = 4 * 3600

    private static let epsilon = 1e-6

    /// True when `date` falls inside `[startHour, endHour)` in `timeZone`.
    /// Supports overnight wrap-around windows (e.g. 22 -> 7) and same-day windows (e.g. 13 -> 15).
    /// Returns false when `startHour == endHour`.
    static func isInQuietHours(
        date: Date,
        startHour: Int,
        endHour: Int,
        timeZone: TimeZone = .current
    ) -> Bool {
        let start = ((startHour % 24) + 24) % 24
        let end = ((endHour % 24) + 24) % 24
        if start == end { return false }
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = timeZone
        let hour = calendar.component(.hour, from: date)
        if start < end {
            return hour >= start && hour < end
        }
        return hour >= start || hour < end
    }

    /// Evaluates whether a notification should fire right now, enforcing quiet hours and deduplication cooldowns.
    static func evaluate(
        comparison: Comparison,
        city: City,
        settings: AlertSettings,
        formatter: UnitFormatter,
        now: Date = Date(),
        radarStart: Date? = nil,
        radarPeakMmH: Double? = nil,
        officialWarnings: [WeatherAdvisory] = [],
        lastFingerprint: String? = nil,
        lastSentAt: Date? = nil,
        localTimeZone: TimeZone = .current
    ) -> AlertNotification? {
        guard settings.divergenceAlertsEnabled else { return nil }
        if settings.quietHoursEnabled,
           isInQuietHours(
               date: now,
               startHour: settings.quietHoursStartHour,
               endHour: settings.quietHoursEndHour,
               timeZone: localTimeZone
           ) {
            return nil
        }

        let cityZone = city.timeZone
        var candidate: AlertNotification?

        if settings.severeWeatherAlertsEnabled {
            let advisories = SevereWeatherEngine.evaluate(
                comparison: comparison,
                officialWarnings: officialWarnings,
                formatter: formatter,
                timeZone: cityZone,
                now: now
            )
            if let top = advisories.first(where: { $0.isOfficial || $0.severity >= .severe }) {
                let badge = top.isOfficial ? top.source : top.severity.label
                let title = "\(city.name) · \(top.title)"
                let body = top.summary.isEmpty ? badge : "\(badge) · \(top.summary)"
                candidate = AlertNotification(
                    kind: .severeWeather,
                    title: title,
                    body: body,
                    fingerprint: "severe|\(city.id)|\(top.id)|\(top.severity.rawValue)",
                    cooldown: severeAlertCooldown
                )
            }
        }

        if candidate == nil, settings.rainStartingAlertsEnabled,
           let body = detectRainStartingAlert(
               comparison: comparison,
               now: now,
               radarStart: radarStart,
               radarPeakMmH: radarPeakMmH,
               timeZone: cityZone
           ) {
            let title = "\(city.name) · Rain starting soon"
            candidate = AlertNotification(
                kind: .rainStarting,
                title: title,
                body: body,
                fingerprint: "\(city.id)|\(title)|\(body)",
                cooldown: rainAlertCooldown
            )
        } else if candidate == nil, let body = detectDivergenceAlert(
            comparison: comparison,
            settings: settings,
            formatter: formatter,
            timeZone: cityZone
        ) {
            let title = "\(city.name) · Models diverge"
            candidate = AlertNotification(
                kind: .divergence,
                title: title,
                body: body,
                fingerprint: "\(city.id)|\(title)|\(body)",
                cooldown: divergenceAlertCooldown
            )
        }

        guard let alert = candidate else { return nil }
        if let lastFingerprint, lastFingerprint == alert.fingerprint, let lastSentAt {
            let elapsed = now.timeIntervalSince(lastSentAt)
            if elapsed >= 0, elapsed < alert.cooldown {
                return nil
            }
        }
        return alert
    }

    /// Concise notification body when rain is expected to begin within the next 2 hours.
    static func detectRainStartingAlert(
        comparison: Comparison,
        now: Date,
        radarStart: Date? = nil,
        radarPeakMmH: Double? = nil,
        timeZone: TimeZone = .current
    ) -> String? {
        guard let nowcast = ConsensusEngine.rainApproachingNowcast(
            in: comparison,
            now: now,
            radarStart: radarStart,
            radarPeakMmH: radarPeakMmH
        ) else { return nil }
        let countdown = ConsensusEngine.formatNowcastCountdown(
            minutes: nowcast.minutesUntilStart,
            approximate: nowcast.source == .models
        )
        let clock = TimeLabels(timeZone: timeZone).time(nowcast.start)
        var parts = ["Rain starting \(countdown) (\(clock))"]
        if nowcast.totalModels > 0 {
            parts.append("\(nowcast.rainyModels)/\(nowcast.totalModels) models")
        }
        if nowcast.intensityTier != .light {
            parts.append(nowcast.intensityTier.label)
        }
        return parts.joined(separator: " · ")
    }

    /// Detects significant model divergence over the next 36 hours.
    /// Priority: rain splits (3 h window) -> gust splits (±2 h tolerance) -> daytime temperature splits.
    static func detectDivergenceAlert(
        comparison: Comparison,
        settings: AlertSettings = AlertSettings(),
        formatter: UnitFormatter = UnitFormatter(temperature: .celsius, wind: .kmh),
        timeZone: TimeZone = .current
    ) -> String? {
        guard comparison.modelIDs.count >= 2, comparison.grid.size > 0 else { return nil }
        let safeRain = settings.rainThresholdMm.isFinite ? settings.rainThresholdMm : 3.0
        let safeTemp = settings.tempSpreadThresholdC.isFinite ? settings.tempSpreadThresholdC : 5.0
        let rainThresholdMm = max(safeRain, 0.5)
        let tempSpreadC = max(safeTemp, 1.5)
        let quietShare = settings.divergenceStrictMode ? 0.5 : 0.4
        let gustThresholdMs = (settings.divergenceStrictMode ? 75.0 : 55.0) / 3.6
        let lookahead = min(comparison.grid.size, lookaheadHours)
        let labels = TimeLabels(timeZone: timeZone)

        if let rain = detectRainAlert(
            comparison: comparison,
            lookahead: lookahead,
            rainThresholdMm: rainThresholdMm,
            quietShare: quietShare,
            labels: labels
        ) {
            return rain
        }
        if let gust = detectGustAlert(
            comparison: comparison,
            lookahead: lookahead,
            gustThresholdMs: gustThresholdMs,
            quietShare: quietShare,
            formatter: formatter,
            labels: labels
        ) {
            return gust
        }
        return detectTemperatureAlert(
            comparison: comparison,
            lookahead: lookahead,
            tempThresholdC: tempSpreadC,
            formatter: formatter,
            timeZone: timeZone,
            labels: labels
        )
    }

    private static func detectRainAlert(
        comparison: Comparison,
        lookahead: Int,
        rainThresholdMm: Double,
        quietShare: Double,
        labels: TimeLabels
    ) -> String? {
        let lastStart = lookahead - rainWindowHours
        guard lastStart >= 0 else { return nil }

        var bestPeakMm = -1.0
        var bestMessage: String?

        for start in 0...lastStart {
            var wettestModel: String?
            var wettestTotal = -1.0
            var reporting = 0
            var dryModels: [String] = []

            for id in comparison.modelIDs {
                var sum = 0.0
                var complete = true
                for h in start..<(start + rainWindowHours) {
                    guard let amt = comparison.sample(id, at: h)?.precipitation, amt.isFinite, amt >= 0 else {
                        complete = false
                        break
                    }
                    sum += amt
                }
                if !complete { continue }
                reporting += 1
                if sum > wettestTotal {
                    wettestTotal = sum
                    wettestModel = id
                }
                if sum < dryThresholdMm - epsilon {
                    dryModels.append(id)
                }
            }

            guard reporting >= 2, let wettestModel else { continue }
            guard wettestTotal >= rainThresholdMm - epsilon else { continue }
            guard Double(dryModels.count) >= Double(reporting) * quietShare - epsilon else { continue }

            if wettestTotal > bestPeakMm {
                bestPeakMm = wettestTotal
                var peakIdx = start
                var peakAmt = -1.0
                for h in start..<(start + rainWindowHours) {
                    let amt = comparison.sample(wettestModel, at: h)?.precipitation ?? 0
                    if amt > peakAmt {
                        peakAmt = amt
                        peakIdx = h
                    }
                }
                let whenText = labels.dayTime(comparison.grid.time(at: peakIdx))
                let rainText = "\(UnitFormatter.fixed(wettestTotal, 1)) mm"
                let dryText = formatModelList(dryModels, total: reporting)
                bestMessage = "\(whenText) · \(shortName(wettestModel)) sees \(rainText) rain vs \(dryText) dry"
            }
        }
        return bestMessage
    }

    private static func detectGustAlert(
        comparison: Comparison,
        lookahead: Int,
        gustThresholdMs: Double,
        quietShare: Double,
        formatter: UnitFormatter,
        labels: TimeLabels
    ) -> String? {
        var bestGustMs = -1.0
        var bestMessage: String?
        let totalHours = comparison.grid.size

        for i in 0..<lookahead {
            let winStart = max(i - gustToleranceHours, 0)
            let winEnd = min(i + gustToleranceHours, totalHours - 1)
            let winSize = winEnd - winStart + 1

            var strongestModel: String?
            var strongestAtHour = -1.0
            var reporting = 0
            var calmModels: [String] = []

            for id in comparison.modelIDs {
                var maxInWin = -1.0
                var count = 0
                for h in winStart...winEnd {
                    if let g = comparison.sample(id, at: h)?.windGusts, g.isFinite, g >= 0 {
                        count += 1
                        if g > maxInWin { maxInWin = g }
                    }
                }
                if count < winSize { continue }
                reporting += 1
                if let atHour = comparison.sample(id, at: i)?.windGusts, atHour.isFinite, atHour > strongestAtHour {
                    strongestAtHour = atHour
                    strongestModel = id
                }
                if maxInWin <= calmGustsMs + epsilon {
                    calmModels.append(id)
                }
            }

            guard reporting >= 2, let strongestModel else { continue }
            guard strongestAtHour >= gustThresholdMs - epsilon else { continue }
            guard Double(calmModels.count) >= Double(reporting) * quietShare - epsilon else { continue }

            if strongestAtHour > bestGustMs {
                bestGustMs = strongestAtHour
                let whenText = labels.dayTime(comparison.grid.time(at: i))
                let gustText = formatter.detailed(strongestAtHour, metric: .wind)
                let calmText = formatModelList(calmModels, total: reporting)
                bestMessage = "\(whenText) · \(shortName(strongestModel)) sees \(gustText) gusts vs \(calmText) calm"
            }
        }
        return bestMessage
    }

    private static func detectTemperatureAlert(
        comparison: Comparison,
        lookahead: Int,
        tempThresholdC: Double,
        formatter: UnitFormatter,
        timeZone: TimeZone,
        labels: TimeLabels
    ) -> String? {
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = timeZone
        var bestSpread = -1.0
        var bestMessage: String?

        for i in 0..<lookahead {
            let time = comparison.grid.time(at: i)
            let comps = calendar.dateComponents([.hour, .minute], from: time)
            let minuteOfDay = (comps.hour ?? 0) * 60 + (comps.minute ?? 0)
            guard (7 * 60)...(22 * 60) ~= minuteOfDay else { continue }

            var highModel: String?
            var highVal = -Double.infinity
            var lowModel: String?
            var lowVal = Double.infinity
            var count = 0

            for id in comparison.modelIDs {
                guard let t = comparison.sample(id, at: i)?.temperature, t.isFinite else { continue }
                count += 1
                if t > highVal { highVal = t; highModel = id }
                if t < lowVal { lowVal = t; lowModel = id }
            }

            guard count >= 2, let highModel, let lowModel else { continue }
            let spread = highVal - lowVal
            guard spread >= tempThresholdC - epsilon else { continue }

            if spread > bestSpread {
                bestSpread = spread
                let whenText = labels.dayTime(time)
                let highText = formatter.temperature(highVal)
                let lowText = formatter.temperature(lowVal)
                bestMessage = "\(whenText) · \(shortName(highModel)) \(highText) vs \(shortName(lowModel)) \(lowText)"
            }
        }
        return bestMessage
    }

    private static func shortName(_ id: String) -> String {
        WeatherModel.named(id)?.shortName ?? id
    }

    private static func formatModelList(_ ids: [String], total: Int) -> String {
        let names = ids.map(shortName)
        if names.isEmpty || names.count > 3 {
            return "\(names.count) of \(total) models"
        }
        if names.count == 1 { return names[0] }
        return "\(names.dropLast().joined(separator: ", ")) & \(names.last!)"
    }
}
