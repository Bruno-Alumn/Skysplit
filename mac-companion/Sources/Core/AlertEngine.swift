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
        title(uses24Hours: true)
    }

    func title(uses24Hours: Bool) -> String {
        guard let window else { return "Off" }
        return "\(TimeLabels.clockHourLabel(window.start, uses24Hours: uses24Hours)) – \(TimeLabels.clockHourLabel(window.end, uses24Hours: uses24Hours))"
    }

    static func formatWindow(enabled: Bool, startHour: Int, endHour: Int, uses24Hours: Bool) -> String {
        guard enabled else { return "Off" }
        return "\(TimeLabels.clockHourLabel(startHour, uses24Hours: uses24Hours))–\(TimeLabels.clockHourLabel(endHour, uses24Hours: uses24Hours))"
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
    let cooldownKey: String
    let severity: WeatherAdvisorySeverity?
    let isOfficial: Bool
    let cooldown: TimeInterval

    /// Escalation rank aligned with Android: `moderate = 1`, `severe = 2`, `extreme = 3`, rain/divergence = `0`.
    var severityRank: Int {
        severity?.rawValue ?? 0
    }

    init(
        kind: Kind,
        title: String,
        body: String,
        fingerprint: String,
        cooldownKey: String? = nil,
        severity: WeatherAdvisorySeverity? = nil,
        isOfficial: Bool = false,
        cooldown: TimeInterval
    ) {
        self.kind = kind
        self.title = title
        self.body = body
        self.fingerprint = fingerprint
        self.cooldownKey = cooldownKey ?? fingerprint
        self.severity = severity
        self.isOfficial = isOfficial
        self.cooldown = cooldown
    }
}

/// Persisted cooldown entry tracking both delivery time and highest delivered severity rank
/// so genuine escalations (`moderate -> severe -> extreme`) bypass lower-severity cooldowns
/// while same/lower severity repeats and downgrades stay suppressed.
struct AlertCooldownEntry: Codable, Equatable, Sendable {
    let sentAt: Date
    let severityRank: Int
    let fingerprint: String

    init(sentAt: Date, severityRank: Int, fingerprint: String) {
        self.sentAt = sentAt
        self.severityRank = max(severityRank, 0)
        self.fingerprint = fingerprint
    }
}

/// Platform-independent interruption tier mapped to `UNNotificationInterruptionLevel` by `NotificationService`.
enum AlertInterruptionTier: String, Equatable, Sendable {
    case timeSensitive
    case active
}

/// Pure, testable `UNUserNotificationCenter` coalescing & deep-link payload builder.
struct AlertNotificationPayload: Equatable, Sendable {
    let identifier: String
    let threadIdentifier: String
    let interruptionTier: AlertInterruptionTier
    let relevanceScore: Double
    let targetTab: PopoverTab
    let cityID: Int
    let kind: AlertNotification.Kind
    let severityRank: Int

    static func build(notification: AlertNotification, cityID: Int) -> AlertNotificationPayload {
        let tier: AlertInterruptionTier = {
            switch notification.kind {
            case .severeWeather:
                return (notification.severity ?? .moderate) >= .severe ? .timeSensitive : .active
            case .rainStarting, .divergence:
                return .active
            }
        }()
        let relevance: Double = {
            switch notification.kind {
            case .severeWeather:
                switch notification.severity {
                case .extreme: return 1.0
                case .severe: return 0.85
                case .moderate, nil: return 0.65
                }
            case .rainStarting: return 0.65
            case .divergence: return 0.45
            }
        }()
        let tab: PopoverTab = notification.kind == .rainStarting ? .radar : .models
        return AlertNotificationPayload(
            identifier: "skysplit.alert.\(cityID).\(notification.kind.rawValue)",
            threadIdentifier: "skysplit.city.\(cityID)",
            interruptionTier: tier,
            relevanceScore: relevance,
            targetTab: tab,
            cityID: cityID,
            kind: notification.kind,
            severityRank: notification.severityRank
        )
    }

    var userInfo: [String: Any] {
        [
            "kind": kind.rawValue,
            "cityID": cityID,
            "tab": targetTab.rawValue,
            "severity": severityRank,
        ]
    }

    struct DeepLink: Equatable, Sendable {
        let cityID: Int?
        let tab: PopoverTab
    }

    /// Validates notification tap `userInfo`, gracefully tolerating `Int`/`NSNumber` bridging and rejecting corrupt values.
    static func parseDeepLink(userInfo: [AnyHashable: Any]) -> DeepLink {
        let kind = (userInfo["kind"] as? String).flatMap(AlertNotification.Kind.init(rawValue:))
        let explicitTab = (userInfo["tab"] as? String).flatMap(PopoverTab.init(rawValue:))
        let resolvedTab: PopoverTab = {
            if let explicitTab, explicitTab == .models || explicitTab == .radar {
                return explicitTab
            }
            return kind == .rainStarting ? .radar : .models
        }()
        let cityID: Int? = {
            if let exact = userInfo["cityID"] as? Int { return exact }
            if let num = userInfo["cityID"] as? NSNumber {
                let d = num.doubleValue
                if d.isFinite, d >= Double(Int.min), d <= Double(Int.max), floor(d) == d {
                    return num.intValue
                }
            }
            return nil
        }()
        return DeepLink(cityID: cityID, tab: resolvedTab)
    }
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
    /// Maximum age for forecast models or official warning caches to trigger alerts (3 hours, parity with Android).
    static let maxFreshAge: TimeInterval = 3 * 3600
    /// Tolerates minor backward NTP clock adjustments (-5 min) without dropping alert dedupe protection.
    static let minorBackwardClockSkewTolerance: TimeInterval = 5 * 60

    private static let epsilon = 1e-6

    /// True when cached forecast or warning data fetched at `fetchedAt` is fresh enough to trigger alerts at `now`.
    /// Rejects non-finite, epoch-0/negative, stale (`>= maxAge`), and far-future (`> 5 min`) timestamps.
    static func isFresh(
        fetchedAt: Date,
        now: Date,
        maxAge: TimeInterval = maxFreshAge
    ) -> Bool {
        let ts = fetchedAt.timeIntervalSince1970
        guard ts.isFinite, ts > 0, maxAge.isFinite, maxAge > 0 else { return false }
        let elapsed = now.timeIntervalSince(fetchedAt)
        return elapsed >= -minorBackwardClockSkewTolerance && elapsed < maxAge
    }

    /// True when an alert sent at `sentAt` is still inside its deduplication cooldown window at `now`.
    /// Tolerates minor backward NTP jitter (`<= 5 min`) while resetting on large backward clock changes.
    static func isCooldownActive(sentAt: Date, now: Date, cooldown: TimeInterval) -> Bool {
        let ts = sentAt.timeIntervalSince1970
        guard ts.isFinite, ts > 0 else { return false }
        let elapsed = now.timeIntervalSince(sentAt)
        return elapsed >= -minorBackwardClockSkewTolerance && elapsed < cooldown
    }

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

    /// Prunes expired/corrupt cooldown entries and caps the map to `maxEntries` most recent keys.
    static func prunedCooldowns(
        _ cooldowns: [String: Date],
        now: Date = Date(),
        maxAge: TimeInterval = 24 * 3600,
        maxEntries: Int = 64
    ) -> [String: Date] {
        let valid = cooldowns.filter { key, sentAt in
            let ts = sentAt.timeIntervalSince1970
            guard !key.isEmpty, ts.isFinite, ts > 0 else { return false }
            let elapsed = now.timeIntervalSince(sentAt)
            return elapsed >= -minorBackwardClockSkewTolerance && elapsed < maxAge
        }
        guard valid.count > maxEntries else { return valid }
        let kept = valid.sorted { $0.value > $1.value }.prefix(maxEntries)
        return Dictionary(uniqueKeysWithValues: kept.map { ($0.key, $0.value) })
    }

    /// Prunes expired/corrupt structured cooldown entries and caps the map to `maxEntries` most recent keys.
    static func prunedCooldownEntries(
        _ entries: [String: AlertCooldownEntry],
        now: Date = Date(),
        maxAge: TimeInterval = 24 * 3600,
        maxEntries: Int = 64
    ) -> [String: AlertCooldownEntry] {
        let valid = entries.filter { key, entry in
            let ts = entry.sentAt.timeIntervalSince1970
            guard !key.isEmpty, ts.isFinite, ts > 0 else { return false }
            let elapsed = now.timeIntervalSince(entry.sentAt)
            return elapsed >= -minorBackwardClockSkewTolerance && elapsed < maxAge
        }
        guard valid.count > maxEntries else { return valid }
        let kept = valid.sorted { $0.value.sentAt > $1.value.sentAt }.prefix(maxEntries)
        return Dictionary(uniqueKeysWithValues: kept.map { ($0.key, $0.value) })
    }

    /// True when `alert` is suppressed by an active cooldown at the same or higher severity.
    /// Genuine severity escalations (`alert.severityRank > recordedRank`) bypass cooldown cleanly.
    static func isSuppressedByCooldown(
        _ alert: AlertNotification,
        now: Date,
        cooldownEntries: [String: AlertCooldownEntry] = [:],
        cooldowns: [String: Date] = [:],
        lastFingerprint: String? = nil,
        lastSentAt: Date? = nil
    ) -> Bool {
        if let entry = cooldownEntries[alert.cooldownKey],
           isCooldownActive(sentAt: entry.sentAt, now: now, cooldown: alert.cooldown),
           alert.severityRank <= entry.severityRank {
            return true
        }
        if let priorSentAt = cooldowns[alert.cooldownKey],
           isCooldownActive(sentAt: priorSentAt, now: now, cooldown: alert.cooldown) {
            let priorRank = inferredLegacySeverityRank(for: alert.cooldownKey)
            if alert.severityRank <= priorRank {
                return true
            }
        }
        if let priorSentAt = cooldowns[alert.fingerprint],
           isCooldownActive(sentAt: priorSentAt, now: now, cooldown: alert.cooldown) {
            let priorRank = inferredLegacySeverityRank(for: alert.fingerprint)
            if alert.severityRank <= priorRank {
                return true
            }
        }
        // Match only legacy fingerprints belonging to the SAME hazard (never suppress an unrelated hazard in the same city).
        if alert.kind == .severeWeather {
            let hazardPipePrefix = alert.cooldownKey + "|"
            let hazardColonPrefix = alert.cooldownKey + ":"
            for (key, entry) in cooldownEntries where key.hasPrefix(hazardPipePrefix) || key.hasPrefix(hazardColonPrefix) {
                guard isCooldownActive(sentAt: entry.sentAt, now: now, cooldown: alert.cooldown) else { continue }
                if alert.severityRank <= entry.severityRank {
                    return true
                }
            }
            for (key, sentAt) in cooldowns where key.hasPrefix(hazardPipePrefix) || key.hasPrefix(hazardColonPrefix) {
                guard isCooldownActive(sentAt: sentAt, now: now, cooldown: alert.cooldown) else { continue }
                if alert.severityRank <= inferredLegacySeverityRank(for: key) {
                    return true
                }
            }
            if let lastFingerprint,
               (lastFingerprint.hasPrefix(hazardPipePrefix) || lastFingerprint.hasPrefix(hazardColonPrefix)),
               let lastSentAt,
               isCooldownActive(sentAt: lastSentAt, now: now, cooldown: alert.cooldown),
               alert.severityRank <= inferredLegacySeverityRank(for: lastFingerprint) {
                return true
            }
        }
        if alert.kind == .rainStarting {
            let rainPrefix = alert.cooldownKey + "|"
            for (key, sentAt) in cooldowns where key.hasPrefix(rainPrefix) {
                if isCooldownActive(sentAt: sentAt, now: now, cooldown: alert.cooldown) {
                    return true
                }
            }
            if let lastFingerprint, lastFingerprint.hasPrefix(rainPrefix), let lastSentAt,
               isCooldownActive(sentAt: lastSentAt, now: now, cooldown: alert.cooldown) {
                return true
            }
        }
        if alert.kind == .divergence,
           let lastFingerprint,
           lastFingerprint.hasPrefix(alert.cooldownKey + "|"),
           let lastSentAt,
           isCooldownActive(sentAt: lastSentAt, now: now, cooldown: alert.cooldown) {
            return true
        }
        if let lastFingerprint, lastFingerprint == alert.fingerprint, let lastSentAt,
           isCooldownActive(sentAt: lastSentAt, now: now, cooldown: alert.cooldown) {
            return true
        }
        return false
    }

    private static func inferredLegacySeverityRank(for key: String) -> Int {
        guard key.hasPrefix("severe|"), let last = key.split(separator: "|").last, let rank = Int(last) else {
            return 0
        }
        return max(rank, 0)
    }

    /// Evaluates whether a notification should fire right now, enforcing freshness gates, quiet hours,
    /// severity-escalation cooldown bypass, and non-shadowing priority fallback.
    static func evaluate(
        comparison: Comparison?,
        city: City,
        settings: AlertSettings,
        formatter: UnitFormatter,
        now: Date = Date(),
        radarStart: Date? = nil,
        radarPeakMmH: Double? = nil,
        officialWarnings: [WeatherAdvisory] = [],
        forecastFetchedAt: Date? = nil,
        isStaleForecast: Bool = false,
        warningsFetchedAt: Date? = nil,
        maxForecastAge: TimeInterval = maxFreshAge,
        maxWarningsAge: TimeInterval = maxFreshAge,
        lastFingerprint: String? = nil,
        lastSentAt: Date? = nil,
        cooldowns: [String: Date] = [:],
        cooldownEntries: [String: AlertCooldownEntry] = [:],
        localTimeZone: TimeZone = .current,
        uses24Hours: Bool? = nil,
        allowExtremeOfficialQuietBypass: Bool = false
    ) -> AlertNotification? {
        guard settings.divergenceAlertsEnabled else { return nil }
        let inQuietHours = settings.quietHoursEnabled && isInQuietHours(
            date: now,
            startHour: settings.quietHoursStartHour,
            endHour: settings.quietHoursEndHour,
            timeZone: localTimeZone
        )
        if inQuietHours && !allowExtremeOfficialQuietBypass {
            return nil
        }

        let isForecastFresh: Bool = {
            guard let comparison, !isStaleForecast, comparison.grid.size > 0 else { return false }
            let lastHourEnd = comparison.grid.time(at: comparison.grid.size - 1).addingTimeInterval(secondsPerHour)
            guard lastHourEnd > now else { return false }
            if let forecastFetchedAt {
                return isFresh(fetchedAt: forecastFetchedAt, now: now, maxAge: maxForecastAge)
            }
            let gridAge = now.timeIntervalSince(comparison.grid.start)
            return gridAge >= -minorBackwardClockSkewTolerance && gridAge < maxForecastAge
        }()

        let areWarningsFresh: Bool = {
            guard !officialWarnings.isEmpty else { return false }
            guard let warningsFetchedAt else { return true }
            return isFresh(fetchedAt: warningsFetchedAt, now: now, maxAge: maxWarningsAge)
        }()

        let cityZone = city.timeZone
        var candidates: [AlertNotification] = []

        if settings.severeWeatherAlertsEnabled {
            let advisories = SevereWeatherEngine.evaluate(
                comparison: isForecastFresh ? comparison : nil,
                officialWarnings: areWarningsFresh ? officialWarnings : [],
                formatter: formatter,
                timeZone: cityZone,
                uses24Hours: uses24Hours,
                now: now
            )
            for advisory in advisories where advisory.isOfficial || advisory.severity >= .severe {
                let badge = advisory.isOfficial ? advisory.source : advisory.severity.label
                let title = "\(city.name) · \(advisory.title)"
                let body = advisory.summary.isEmpty ? badge : "\(badge) · \(advisory.summary)"
                let hazardKey = advisory.isOfficial ? advisory.id : "consensus:\(advisory.kind.rawValue)"
                candidates.append(
                    AlertNotification(
                        kind: .severeWeather,
                        title: title,
                        body: body,
                        fingerprint: "severe|\(city.id)|\(advisory.id)|\(advisory.severity.rawValue)",
                        cooldownKey: "severe|\(city.id)|\(hazardKey)",
                        severity: advisory.severity,
                        isOfficial: advisory.isOfficial,
                        cooldown: severeAlertCooldown
                    )
                )
            }
        }

        if !inQuietHours, isForecastFresh, let comparison {
            if settings.rainStartingAlertsEnabled,
               let nowcast = ConsensusEngine.rainApproachingNowcast(
                   in: comparison,
                   now: now,
                   radarStart: radarStart,
                   radarPeakMmH: radarPeakMmH
               ) {
                let body = formatRainStartingAlert(nowcast: nowcast, timeZone: cityZone, uses24Hours: uses24Hours)
                let title = "\(city.name) · Rain starting soon"
                let startHourBucket = Int((nowcast.start.timeIntervalSince1970 / secondsPerHour).rounded(.down))
                let fingerprint = "rain|\(city.id)|\(startHourBucket)"
                let cooldownKey = "rain|\(city.id)"
                candidates.append(
                    AlertNotification(
                        kind: .rainStarting,
                        title: title,
                        body: body,
                        fingerprint: fingerprint,
                        cooldownKey: cooldownKey,
                        severity: nil,
                        isOfficial: false,
                        cooldown: rainAlertCooldown
                    )
                )
            }
            if let divergence = detectDivergenceAlertDetail(
                comparison: comparison,
                settings: settings,
                formatter: formatter,
                timeZone: cityZone,
                uses24Hours: uses24Hours,
                now: now
            ) {
                let title = "\(city.name) · Models diverge"
                candidates.append(
                    AlertNotification(
                        kind: .divergence,
                        title: title,
                        body: divergence.body,
                        fingerprint: "divergence|\(city.id)|\(divergence.key)",
                        cooldownKey: "divergence|\(city.id)|\(divergence.category)",
                        severity: nil,
                        isOfficial: false,
                        cooldown: divergenceAlertCooldown
                    )
                )
            }
        }

        for alert in candidates {
            if inQuietHours {
                guard alert.kind == .severeWeather, alert.isOfficial, alert.severity == .extreme else { continue }
            }
            if !isSuppressedByCooldown(
                alert,
                now: now,
                cooldownEntries: cooldownEntries,
                cooldowns: cooldowns,
                lastFingerprint: lastFingerprint,
                lastSentAt: lastSentAt
            ) {
                return alert
            }
        }
        return nil
    }

    /// Concise notification body when rain is expected to begin within the next 2 hours.
    static func detectRainStartingAlert(
        comparison: Comparison,
        now: Date,
        radarStart: Date? = nil,
        radarPeakMmH: Double? = nil,
        timeZone: TimeZone = .current,
        uses24Hours: Bool? = nil
    ) -> String? {
        guard let nowcast = ConsensusEngine.rainApproachingNowcast(
            in: comparison,
            now: now,
            radarStart: radarStart,
            radarPeakMmH: radarPeakMmH
        ) else { return nil }
        return formatRainStartingAlert(nowcast: nowcast, timeZone: timeZone, uses24Hours: uses24Hours)
    }

    private static func formatRainStartingAlert(
        nowcast: RainNowcast,
        timeZone: TimeZone,
        uses24Hours: Bool?
    ) -> String {
        let countdown = ConsensusEngine.formatNowcastCountdown(
            minutes: nowcast.minutesUntilStart,
            approximate: nowcast.source == .models
        )
        let clock = TimeLabels(timeZone: timeZone, uses24Hours: uses24Hours).time(nowcast.start)
        var parts = ["Rain starting \(countdown) (\(clock))"]
        if nowcast.totalModels > 0 {
            parts.append(UnitFormatter.modelRatio(nowcast.rainyModels, of: nowcast.totalModels))
        }
        if nowcast.intensityTier != .light {
            parts.append(nowcast.intensityTier.label)
        }
        return parts.joined(separator: " · ")
    }

    private struct DivergenceDetail {
        let key: String
        let category: String
        let hourBucket: Int
        let body: String
    }

    /// Detects significant model divergence over the next 36 hours.
    /// Priority: rain splits (3 h window) -> gust splits (±2 h tolerance) -> daytime temperature splits.
    static func detectDivergenceAlert(
        comparison: Comparison,
        settings: AlertSettings = AlertSettings(),
        formatter: UnitFormatter = UnitFormatter(temperature: .celsius, wind: .kmh),
        timeZone: TimeZone = .current,
        uses24Hours: Bool? = nil,
        now: Date? = nil
    ) -> String? {
        detectDivergenceAlertDetail(
            comparison: comparison,
            settings: settings,
            formatter: formatter,
            timeZone: timeZone,
            uses24Hours: uses24Hours,
            now: now
        )?.body
    }

    private static func detectDivergenceAlertDetail(
        comparison: Comparison,
        settings: AlertSettings,
        formatter: UnitFormatter,
        timeZone: TimeZone,
        uses24Hours: Bool?,
        now: Date? = nil
    ) -> DivergenceDetail? {
        guard comparison.modelIDs.count >= 2, comparison.grid.size > 0 else { return nil }
        let safeRain = settings.rainThresholdMm.isFinite ? settings.rainThresholdMm : 3.0
        let safeTemp = settings.tempSpreadThresholdC.isFinite ? settings.tempSpreadThresholdC : 5.0
        let rainThresholdMm = max(safeRain, 0.5)
        let tempSpreadC = max(safeTemp, 1.5)
        let quietShare = settings.divergenceStrictMode ? 0.5 : 0.4
        let gustThresholdMs = (settings.divergenceStrictMode ? 75.0 : 55.0) / 3.6
        let lookahead = min(comparison.grid.size, lookaheadHours)
        let labels = TimeLabels(timeZone: timeZone, uses24Hours: uses24Hours)

        if let rain = detectRainAlert(
            comparison: comparison,
            lookahead: lookahead,
            rainThresholdMm: rainThresholdMm,
            quietShare: quietShare,
            formatter: formatter,
            labels: labels,
            now: now
        ) {
            return rain
        }
        if let gust = detectGustAlert(
            comparison: comparison,
            lookahead: lookahead,
            gustThresholdMs: gustThresholdMs,
            quietShare: quietShare,
            formatter: formatter,
            labels: labels,
            now: now
        ) {
            return gust
        }
        return detectTemperatureAlert(
            comparison: comparison,
            lookahead: lookahead,
            tempThresholdC: tempSpreadC,
            formatter: formatter,
            timeZone: timeZone,
            labels: labels,
            now: now
        )
    }

    private static func detectRainAlert(
        comparison: Comparison,
        lookahead: Int,
        rainThresholdMm: Double,
        quietShare: Double,
        formatter: UnitFormatter,
        labels: TimeLabels,
        now: Date?
    ) -> DivergenceDetail? {
        let lastStart = lookahead - rainWindowHours
        guard lastStart >= 0 else { return nil }

        var bestPeakMm = -1.0
        var bestDetail: DivergenceDetail?

        for start in 0...lastStart {
            if let now, comparison.grid.time(at: start).addingTimeInterval(secondsPerHour) <= now {
                continue
            }
            var wettestModel: String?
            var wettestTotal = -1.0
            var reporting = 0
            var dryModels: [String] = []

            for id in comparison.modelIDs {
                var sum = 0.0
                var complete = true
                for h in start..<(start + rainWindowHours) {
                    guard let sample = comparison.sample(id, at: h),
                          let amt = ConsensusEngine.sanitizedMetricValue(sample, metric: .rain) else {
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
                let peakTime = comparison.grid.time(at: peakIdx)
                let whenText = labels.dayTime(peakTime)
                let rainText = formatter.detailed(wettestTotal, metric: .rain)
                let dryText = formatModelList(dryModels, total: reporting)
                let hourBucket = Int((peakTime.timeIntervalSince1970 / secondsPerHour).rounded(.down))
                bestDetail = DivergenceDetail(
                    key: "rain|\(hourBucket)|\(wettestModel)",
                    category: "rain",
                    hourBucket: hourBucket,
                    body: "\(whenText) · \(shortName(wettestModel)) sees \(rainText) rain vs \(dryText) dry"
                )
            }
        }
        return bestDetail
    }

    private static func detectGustAlert(
        comparison: Comparison,
        lookahead: Int,
        gustThresholdMs: Double,
        quietShare: Double,
        formatter: UnitFormatter,
        labels: TimeLabels,
        now: Date?
    ) -> DivergenceDetail? {
        var bestGustMs = -1.0
        var bestDetail: DivergenceDetail?
        let totalHours = comparison.grid.size

        for i in 0..<lookahead {
            if let now, comparison.grid.time(at: i).addingTimeInterval(secondsPerHour) <= now {
                continue
            }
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
                let peakTime = comparison.grid.time(at: i)
                let whenText = labels.dayTime(peakTime)
                let gustText = formatter.detailed(strongestAtHour, metric: .wind)
                let calmText = formatModelList(calmModels, total: reporting)
                let hourBucket = Int((peakTime.timeIntervalSince1970 / secondsPerHour).rounded(.down))
                bestDetail = DivergenceDetail(
                    key: "gust|\(hourBucket)|\(strongestModel)",
                    category: "gust",
                    hourBucket: hourBucket,
                    body: "\(whenText) · \(shortName(strongestModel)) sees \(gustText) gusts vs \(calmText) calm"
                )
            }
        }
        return bestDetail
    }

    private static func detectTemperatureAlert(
        comparison: Comparison,
        lookahead: Int,
        tempThresholdC: Double,
        formatter: UnitFormatter,
        timeZone: TimeZone,
        labels: TimeLabels,
        now: Date?
    ) -> DivergenceDetail? {
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = timeZone
        var bestSpread = -1.0
        var bestDetail: DivergenceDetail?

        for i in 0..<lookahead {
            let time = comparison.grid.time(at: i)
            if let now, time.addingTimeInterval(secondsPerHour) <= now {
                continue
            }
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
                let hourBucket = Int((time.timeIntervalSince1970 / secondsPerHour).rounded(.down))
                bestDetail = DivergenceDetail(
                    key: "temp|\(hourBucket)|\(highModel)|\(lowModel)",
                    category: "temp",
                    hourBucket: hourBucket,
                    body: "\(whenText) · \(shortName(highModel)) \(highText) vs \(shortName(lowModel)) \(lowText)"
                )
            }
        }
        return bestDetail
    }

    private static func shortName(_ id: String) -> String {
        WeatherModel.named(id)?.shortName ?? id
    }

    private static func formatModelList(_ ids: [String], total: Int) -> String {
        let names = ids.map(shortName)
        if names.isEmpty || names.count > 3 {
            return "\(names.count) of \(UnitFormatter.plural(total, "model"))"
        }
        if names.count == 1 { return names[0] }
        return "\(names.dropLast().joined(separator: ", ")) & \(names.last!)"
    }
}
