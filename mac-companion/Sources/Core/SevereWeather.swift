// SPDX-License-Identifier: LGPL-3.0-only
import Foundation

enum OfficialWarningProvider: String, Equatable, Sendable {
    case nws
    case metNorway
    case brightSkyDWD
}

struct OfficialWarningEndpoint: Equatable, Sendable {
    let provider: OfficialWarningProvider
    let url: URL
}

enum WeatherAdvisorySeverity: Int, Comparable, Codable, Sendable {
    case moderate = 1
    case severe = 2
    case extreme = 3

    static func < (lhs: WeatherAdvisorySeverity, rhs: WeatherAdvisorySeverity) -> Bool {
        lhs.rawValue < rhs.rawValue
    }

    var label: String {
        switch self {
        case .moderate: return "Advisory"
        case .severe: return "Watch"
        case .extreme: return "Warning"
        }
    }
}

enum WeatherAdvisoryKind: String, Codable, Equatable, Sendable {
    case official
    case windGusts
    case heavyRain
    case thunderstorm
    case extremeHeat
    case extremeCold
    case freezingRain
}

/// Calm minimalist weather advisory produced either by an official meteorological service
/// (NOAA NWS, MET Norway MetAlerts, DWD Bright Sky) or by extreme 24h consensus thresholds.
struct WeatherAdvisory: Codable, Equatable, Identifiable, Sendable {
    let id: String
    let kind: WeatherAdvisoryKind
    let severity: WeatherAdvisorySeverity
    let title: String
    let summary: String
    let description: String?
    let source: String
    let onset: Date?
    let expires: Date?
    let peakHourIndex: Int?
    let isOfficial: Bool
}

struct OfficialWarningsCache: Codable, Equatable, Sendable {
    let fetchedAt: Date
    let warnings: [WeatherAdvisory]
}

/// Pure severe-weather advisory evaluator mirroring Android's `SevereWeatherEngine`.
enum SevereWeatherEngine {
    static let lookaheadHours = 24
    static let precipRollingWindowHours = 6
    /// Maximum age past onset for an open-ended official warning (missing `expires`) before suppressing it.
    static let maxOpenEndedOnsetAge: TimeInterval = 24 * 3600

    static let severeGustMs = 70.0 / 3.6
    static let extremeGustMs = 90.0 / 3.6
    static let severeHourlyRainMm = 8.0
    static let extremeHourlyRainMm = 15.0
    static let severe6hRainMm = 25.0
    static let extreme6hRainMm = 40.0
    static let severeHeatC = 36.0
    static let extremeHeatC = 40.0
    static let severeColdC = -12.0
    static let extremeColdC = -20.0

    private static let epsilon = 1e-6

    static func evaluate(
        comparison: Comparison?,
        officialWarnings: [WeatherAdvisory] = [],
        formatter: UnitFormatter = UnitFormatter(temperature: .celsius, wind: .kmh),
        timeZone: TimeZone = .current,
        uses24Hours: Bool? = nil,
        now: Date = Date()
    ) -> [WeatherAdvisory] {
        var bestByKey: [String: WeatherAdvisory] = [:]
        var idToKey: [String: String] = [:]
        for warning in officialWarnings {
            let trimmedTitle = warning.title.trimmingCharacters(in: .whitespacesAndNewlines)
            guard !trimmedTitle.isEmpty else { continue }
            if let onset = warning.onset, !onset.timeIntervalSince1970.isFinite { continue }
            if let expires = warning.expires {
                guard expires.timeIntervalSince1970.isFinite else { continue }
                if expires <= now { continue }
                if let onset = warning.onset, expires <= onset { continue }
            } else if let onset = warning.onset {
                let age = now.timeIntervalSince(onset)
                if !age.isFinite || age > maxOpenEndedOnsetAge { continue }
            }
            let semanticKey = officialSemanticKey(warning)
            let key = idToKey[warning.id] ?? semanticKey
            if let existing = bestByKey[key] {
                if isPreferredOfficial(warning, over: existing) {
                    bestByKey[key] = warning
                }
            } else {
                bestByKey[key] = warning
            }
            idToKey[warning.id] = key
        }
        let activeOfficial = Array(bestByKey.values)

        let consensusAdvisories: [WeatherAdvisory]
        if let comparison {
            consensusAdvisories = detectConsensusAdvisories(
                in: comparison,
                formatter: formatter,
                timeZone: timeZone,
                uses24Hours: uses24Hours,
                now: now
            )
        } else {
            consensusAdvisories = []
        }

        let filteredConsensus = consensusAdvisories.filter { consensus in
            if let expires = consensus.expires, expires <= now { return false }
            return !activeOfficial.contains { official in officialCoversKind(official, kind: consensus.kind) }
        }

        return (activeOfficial + filteredConsensus).sorted { lhs, rhs in
            if lhs.severity != rhs.severity { return lhs.severity > rhs.severity }
            if lhs.isOfficial != rhs.isOfficial { return lhs.isOfficial }
            let lOnset = lhs.onset ?? .distantFuture
            let rOnset = rhs.onset ?? .distantFuture
            return lOnset < rOnset
        }
    }

    static func detectConsensusAdvisories(
        in comparison: Comparison,
        formatter: UnitFormatter = UnitFormatter(temperature: .celsius, wind: .kmh),
        timeZone: TimeZone = .current,
        uses24Hours: Bool? = nil,
        now: Date? = nil
    ) -> [WeatherAdvisory] {
        guard comparison.grid.size > 0 else { return [] }
        let labels = TimeLabels(timeZone: timeZone, uses24Hours: uses24Hours)
        var advisories: [WeatherAdvisory] = []

        func isPastHour(_ index: Int) -> Bool {
            guard let now else { return false }
            return comparison.grid.time(at: index).addingTimeInterval(secondsPerHour) <= now
        }

        guard let startIdx = (0..<comparison.grid.size).first(where: { !isPastHour($0) }) else {
            return []
        }
        let endIdx = min(startIdx + lookaheadHours, comparison.grid.size)

        // 1. Wind Gusts
        var peakGustMs = -1.0
        var peakGustIdx = -1
        var gustSupport = 0
        var gustTotal = 0
        for i in startIdx..<endIdx {
            if isPastHour(i) { continue }
            guard let medianGust = comparison.consensus[i].windGusts?.median, medianGust.isFinite else { continue }
            if medianGust > peakGustMs {
                peakGustMs = medianGust
                peakGustIdx = i
                var support = 0
                var total = 0
                for id in comparison.modelIDs {
                    guard let g = comparison.sample(id, at: i)?.windGusts, g.isFinite else { continue }
                    total += 1
                    if g >= severeGustMs - epsilon { support += 1 }
                }
                gustSupport = support
                gustTotal = total
            }
        }
        if peakGustIdx >= 0, peakGustMs >= severeGustMs - epsilon {
            let isExtreme = peakGustMs >= extremeGustMs - epsilon
            let peakDate = comparison.grid.time(at: peakGustIdx)
            let clock = labels.time(peakDate)
            let gustText = formatter.detailed(peakGustMs, metric: .wind)
            let modelSuffix = gustTotal >= 2 ? " · \(gustSupport)/\(gustTotal) models" : ""
            advisories.append(
                WeatherAdvisory(
                    id: "consensus:wind:\(Int(peakDate.timeIntervalSince1970 / secondsPerHour))",
                    kind: .windGusts,
                    severity: isExtreme ? .extreme : .severe,
                    title: isExtreme ? "Extreme wind gusts" : "Strong wind gusts",
                    summary: "Gusts up to \(gustText) around \(clock)\(modelSuffix)",
                    description: "Multi-model consensus forecasts wind gusts peaking at \(gustText) near \(clock). Expect difficult outdoor and travel conditions.",
                    source: "Consensus",
                    onset: peakDate,
                    expires: peakDate.addingTimeInterval(3 * secondsPerHour),
                    peakHourIndex: peakGustIdx,
                    isOfficial: false
                )
            )
        }

        // 2. Heavy / Extreme Precipitation (hourly spike OR 6h cumulative)
        var peakHourlyRain = -1.0
        var peakHourlyIdx = -1
        for i in startIdx..<endIdx {
            if isPastHour(i) { continue }
            if let mm = comparison.consensus[i][.rain]?.median, mm.isFinite, mm > peakHourlyRain {
                peakHourlyRain = mm
                peakHourlyIdx = i
            }
        }
        var peak6hRain = -1.0
        var peak6hStart = -1
        if endIdx - startIdx >= precipRollingWindowHours {
            for start in startIdx...(endIdx - precipRollingWindowHours) {
                if isPastHour(start) { continue }
                var sum = 0.0
                var hasAny = false
                for h in start..<(start + precipRollingWindowHours) {
                    if let mm = comparison.consensus[h][.rain]?.median, mm.isFinite, mm >= 0 {
                        sum += mm
                        hasAny = true
                    }
                }
                if hasAny, sum > peak6hRain {
                    peak6hRain = sum
                    peak6hStart = start
                }
            }
        }
        let hourlyTrigger = peakHourlyIdx >= 0 && peakHourlyRain >= severeHourlyRainMm - epsilon
        let rollingTrigger = peak6hStart >= 0 && peak6hRain >= severe6hRainMm - epsilon
        if hourlyTrigger || rollingTrigger {
            let hourlyExtreme = peakHourlyIdx >= 0 && peakHourlyRain >= extremeHourlyRainMm - epsilon
            let rollingExtreme = peak6hStart >= 0 && peak6hRain >= extreme6hRainMm - epsilon
            let isExtreme = hourlyExtreme || rollingExtreme
            // When 6h cumulative rainfall is extreme while hourly peak is only severe, report the extreme 6h total.
            let useHourly = hourlyExtreme || (!rollingExtreme && hourlyTrigger)
            let idx = useHourly ? peakHourlyIdx : peak6hStart
            let peakDate = comparison.grid.time(at: idx)
            let clock = labels.time(peakDate)
            let detail = useHourly
                ? "Up to \(formatter.detailed(peakHourlyRain, metric: .rain))/h around \(clock)"
                : "\(formatter.detailed(peak6hRain, metric: .rain)) over 6 h from \(clock)"
            let rainSuffix: String
            if useHourly {
                if let ra = comparison.consensus[idx].rainAgreement, ra.totalModels >= 2 {
                    rainSuffix = " · \(ra.rainyModels)/\(ra.totalModels) models"
                } else {
                    rainSuffix = ""
                }
            } else {
                var rainyIn6h = 0
                var reportingIn6h = 0
                let windowEnd = min(peak6hStart + precipRollingWindowHours, endIdx)
                for id in comparison.modelIDs {
                    var modelReported = false
                    var modelRainy = false
                    for h in peak6hStart..<windowEnd {
                        guard let amt = comparison.sample(id, at: h)?.rainAmount, amt.isFinite else { continue }
                        modelReported = true
                        if ConsensusEngine.isRain(amt) { modelRainy = true }
                    }
                    if modelReported {
                        reportingIn6h += 1
                        if modelRainy { rainyIn6h += 1 }
                    }
                }
                rainSuffix = reportingIn6h >= 2 ? " · \(rainyIn6h)/\(reportingIn6h) models" : ""
            }
            advisories.append(
                WeatherAdvisory(
                    id: "consensus:rain:\(Int(peakDate.timeIntervalSince1970 / secondsPerHour))",
                    kind: .heavyRain,
                    severity: isExtreme ? .extreme : .severe,
                    title: isExtreme ? "Extreme rainfall" : "Heavy precipitation",
                    summary: "\(detail)\(rainSuffix)",
                    description: "Multi-model consensus indicates intense precipitation (\(detail)). Watch for localized flooding and reduced visibility.",
                    source: "Consensus",
                    onset: peakDate,
                    expires: peakDate.addingTimeInterval(6 * secondsPerHour),
                    peakHourIndex: idx,
                    isOfficial: false
                )
            )
        }

        // 3. Thunderstorms / Hail (WMO 95..99)
        var thunderIdx = -1
        var thunderHail = false
        var thunderCount = 0
        var thunderReporting = 0
        for i in startIdx..<endIdx {
            if isPastHour(i) { continue }
            var tCount = 0
            var hailCount = 0
            var reporting = 0
            for id in comparison.modelIDs {
                guard let code = comparison.sample(id, at: i)?.weatherCode else { continue }
                reporting += 1
                if (95...99).contains(code) {
                    tCount += 1
                    if code == 96 || code == 99 { hailCount += 1 }
                }
            }
            if reporting > 0, tCount * 2 >= reporting {
                if thunderIdx < 0 || (hailCount > 0 && !thunderHail) {
                    thunderIdx = i
                    thunderHail = hailCount > 0
                    thunderCount = tCount
                    thunderReporting = reporting
                }
            }
        }
        if thunderIdx >= 0 {
            let date = comparison.grid.time(at: thunderIdx)
            let clock = labels.time(date)
            let modelSuffix = thunderReporting >= 2 ? " · \(thunderCount)/\(thunderReporting) models" : ""
            advisories.append(
                WeatherAdvisory(
                    id: "consensus:thunder:\(Int(date.timeIntervalSince1970 / secondsPerHour))",
                    kind: .thunderstorm,
                    severity: thunderHail ? .extreme : .severe,
                    title: thunderHail ? "Severe thunderstorm & hail" : "Thunderstorms expected",
                    summary: "Convective activity near \(clock)\(modelSuffix)",
                    description: "Weather models indicate thunderstorm risk around \(clock). Expect lightning, sudden wind gusts, and brief downpours.",
                    source: "Consensus",
                    onset: date,
                    expires: date.addingTimeInterval(3 * secondsPerHour),
                    peakHourIndex: thunderIdx,
                    isOfficial: false
                )
            )
        }

        // 4. Freezing Rain / Ice (WMO 56/57/66/67)
        var iceIdx = -1
        var iceCount = 0
        var iceReporting = 0
        for i in startIdx..<endIdx {
            if isPastHour(i) { continue }
            var fCount = 0
            var reporting = 0
            for id in comparison.modelIDs {
                guard let code = comparison.sample(id, at: i)?.weatherCode else { continue }
                reporting += 1
                if code == 56 || code == 57 || code == 66 || code == 67 { fCount += 1 }
            }
            if reporting > 0, fCount * 2 >= reporting {
                iceIdx = i
                iceCount = fCount
                iceReporting = reporting
                break
            }
        }
        if iceIdx >= 0 {
            let date = comparison.grid.time(at: iceIdx)
            let clock = labels.time(date)
            let modelSuffix = iceReporting >= 2 ? " · \(iceCount)/\(iceReporting) models" : ""
            advisories.append(
                WeatherAdvisory(
                    id: "consensus:ice:\(Int(date.timeIntervalSince1970 / secondsPerHour))",
                    kind: .freezingRain,
                    severity: .severe,
                    title: "Freezing rain risk",
                    summary: "Icy precipitation around \(clock)\(modelSuffix)",
                    description: "Models forecast freezing rain or drizzle near \(clock). Roads and sidewalks may become slick rapidly.",
                    source: "Consensus",
                    onset: date,
                    expires: date.addingTimeInterval(3 * secondsPerHour),
                    peakHourIndex: iceIdx,
                    isOfficial: false
                )
            )
        }

        // 5. Extreme Heat / Cold
        var maxHeatC = -Double.infinity
        var maxHeatIdx = -1
        var minColdC = Double.infinity
        var minColdIdx = -1
        for i in startIdx..<endIdx {
            if isPastHour(i) { continue }
            let c = comparison.consensus[i]
            let apparent = c.apparentTemperature.flatMap { $0.isFinite ? $0 : nil }
            let temp = (c[.temperature]?.median).flatMap { $0.isFinite ? $0 : nil }
            guard let effective = apparent ?? temp else { continue }
            if effective > maxHeatC { maxHeatC = effective; maxHeatIdx = i }
            if effective < minColdC { minColdC = effective; minColdIdx = i }
        }
        if maxHeatIdx >= 0, maxHeatC >= severeHeatC - epsilon {
            let isExtreme = maxHeatC >= extremeHeatC - epsilon
            let date = comparison.grid.time(at: maxHeatIdx)
            let clock = labels.time(date)
            let tempText = formatter.temperature(maxHeatC)
            let prefix = comparison.consensus[maxHeatIdx].apparentTemperature != nil ? "Feels like \(tempText)" : "Peaks at \(tempText)"
            advisories.append(
                WeatherAdvisory(
                    id: "consensus:heat:\(Int(date.timeIntervalSince1970 / secondsPerHour))",
                    kind: .extremeHeat,
                    severity: isExtreme ? .extreme : .severe,
                    title: isExtreme ? "Extreme heat" : "Heat advisory",
                    summary: "\(prefix) around \(clock)",
                    description: "Consensus heat peaks near \(tempText) around \(clock). Stay hydrated and limit strenuous midday exposure.",
                    source: "Consensus",
                    onset: date,
                    expires: date.addingTimeInterval(4 * secondsPerHour),
                    peakHourIndex: maxHeatIdx,
                    isOfficial: false
                )
            )
        }
        if minColdIdx >= 0, minColdC <= severeColdC + epsilon {
            let isExtreme = minColdC <= extremeColdC + epsilon
            let date = comparison.grid.time(at: minColdIdx)
            let clock = labels.time(date)
            let tempText = formatter.temperature(minColdC)
            let prefix = comparison.consensus[minColdIdx].apparentTemperature != nil ? "Wind chill \(tempText)" : "Drops to \(tempText)"
            advisories.append(
                WeatherAdvisory(
                    id: "consensus:cold:\(Int(date.timeIntervalSince1970 / secondsPerHour))",
                    kind: .extremeCold,
                    severity: isExtreme ? .extreme : .severe,
                    title: isExtreme ? "Extreme cold" : "Cold advisory",
                    summary: "\(prefix) around \(clock)",
                    description: "Consensus cold dips to \(tempText) around \(clock). Dress in insulated layers and protect exposed skin.",
                    source: "Consensus",
                    onset: date,
                    expires: date.addingTimeInterval(4 * secondsPerHour),
                    peakHourIndex: minColdIdx,
                    isOfficial: false
                )
            )
        }

        return advisories
    }

    static func officialCoversKind(_ official: WeatherAdvisory, kind: WeatherAdvisoryKind) -> Bool {
        if kind == .official { return false }
        if official.kind == kind { return true }
        let text = "\(official.title) \(official.summary)".lowercased()
        switch kind {
        case .windGusts:
            return containsWord(text, "wind") || containsWord(text, "winds")
                || containsWord(text, "gale") || containsWord(text, "gales")
                || containsWord(text, "storm") || containsWord(text, "vind")
                || containsWord(text, "kuling") || text.contains("böen") || text.contains("vindkast")
        case .heavyRain:
            return containsWord(text, "rain") || containsWord(text, "rainfall") || containsWord(text, "downpour")
                || text.contains("flood") || text.contains("regen") || text.contains("nedbør")
        case .thunderstorm:
            return text.contains("thunder") || text.contains("gewitter") || containsWord(text, "lyn") || text.contains("torden")
        case .extremeHeat:
            return containsWord(text, "heat") || containsWord(text, "heatwave") || text.contains("hitze")
        case .extremeCold:
            return containsWord(text, "cold") || containsWord(text, "freeze") || containsWord(text, "freezing")
                || containsWord(text, "frost") || text.contains("kälte")
        case .freezingRain:
            return containsWord(text, "ice") || containsWord(text, "icy") || containsWord(text, "freezing")
                || containsWord(text, "sleet") || containsWord(text, "glaze") || containsWord(text, "is")
                || text.contains("glätte") || text.contains("glattis")
                || text.contains("isdekke") || text.contains("isingsfare")
                || text.contains("underkjølt")
        case .official:
            return false
        }
    }

    private static func officialSemanticKey(_ warning: WeatherAdvisory) -> String {
        let normSource = warning.source.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        let normTitle = warning.title
            .trimmingCharacters(in: .whitespacesAndNewlines)
            .split(whereSeparator: \.isWhitespace)
            .joined(separator: " ")
            .lowercased()
        let onsetSec = warning.onset.map { Int64($0.timeIntervalSince1970.rounded()) } ?? Int64.min
        let expiresSec = warning.expires.map { Int64($0.timeIntervalSince1970.rounded()) } ?? Int64.max
        return "\(normSource)|\(normTitle)|\(onsetSec)|\(expiresSec)"
    }

    private static func isPreferredOfficial(_ candidate: WeatherAdvisory, over existing: WeatherAdvisory) -> Bool {
        if candidate.severity != existing.severity {
            return candidate.severity > existing.severity
        }
        let candExp = candidate.expires ?? .distantPast
        let existExp = existing.expires ?? .distantPast
        if candExp != existExp {
            return candExp > existExp
        }
        let candDescLen = candidate.description?.trimmingCharacters(in: .whitespacesAndNewlines).count ?? 0
        let existDescLen = existing.description?.trimmingCharacters(in: .whitespacesAndNewlines).count ?? 0
        return candDescLen > existDescLen
    }

    private static func containsWord(_ haystack: String, _ word: String) -> Bool {
        let tokens = haystack.split { !$0.isLetter && !$0.isNumber }
        return tokens.contains { $0 == word }
    }

    /// Splits trailing `· Until ...` expiry out of `summary` so the clock token stays pinned
    /// and never truncates mid-time.
    static func splitSummaryAndExpiry(
        _ advisory: WeatherAdvisory,
        timeLabels: TimeLabels
    ) -> (body: String, expiry: String?) {
        if let range = advisory.summary.range(of: " · Until ", options: .backwards) {
            let body = String(advisory.summary[..<range.lowerBound])
            let expiry = "Until " + String(advisory.summary[range.upperBound...])
            return (body, expiry)
        }
        if let expires = advisory.expires, advisory.isOfficial {
            return (advisory.summary, "Until \(timeLabels.time(expires))")
        }
        return (advisory.summary, nil)
    }

    /// Formats a collapsed severe advisory summary with clean word-boundary truncation
    /// before its pinned `· Until ...` expiry token (never cutting mid-word or leaving
    /// dangling punctuation/prepositions before `…`).
    static func collapsedSummary(
        _ advisory: WeatherAdvisory,
        timeLabels: TimeLabels,
        fits: (String) -> Bool
    ) -> (body: String, expiry: String?) {
        let split = splitSummaryAndExpiry(advisory, timeLabels: timeLabels)
        let body = UnitFormatter.fitWordBoundary(split.body, fits: fits)
        let expiry = split.expiry.map { UnitFormatter.nonBreakingUnits($0) }
        return (body, expiry)
    }

    /// Character-budget convenience wrapper around `collapsedSummary(_:timeLabels:fits:)`.
    static func collapsedSummary(
        _ advisory: WeatherAdvisory,
        timeLabels: TimeLabels,
        maxBodyCharacters: Int
    ) -> (body: String, expiry: String?) {
        collapsedSummary(advisory, timeLabels: timeLabels) { $0.count <= maxBodyCharacters }
    }
}

/// Errors thrown by `SevereWeatherParser.parseStrict` when an endpoint returns HTML or malformed/error JSON.
enum SevereWeatherParseError: Error, Equatable, Sendable {
    case captivePortalHTML
    case invalidPayload
}

/// JSON parsers for NOAA NWS, MET Norway MetAlerts 2.0, and Bright Sky DWD official weather warnings.
enum SevereWeatherParser {
    private struct GeoJSONResponse: Decodable {
        struct Feature: Decodable {
            struct Properties: Decodable {
                let id: String?
                let status: String?
                let event: String?
                let eventAwarenessName: String?
                let eventAwarenessNameSnake: String?
                let headline: String?
                let description: String?
                let instruction: String?
                let severity: String?
                let awarenessLevel: String?
                let awarenessLevelSnake: String?
                let senderName: String?
                let onset: String?
                let effective: String?
                let expires: String?
                let ends: String?
                let eventEndingTime: String?
                let eventEndingTimeSnake: String?

                enum CodingKeys: String, CodingKey {
                    case id, status, event, eventAwarenessName, headline, description, instruction
                    case severity, awarenessLevel, senderName, onset, effective, expires, ends, eventEndingTime
                    case eventAwarenessNameSnake = "event_awareness_name"
                    case awarenessLevelSnake = "awareness_level"
                    case eventEndingTimeSnake = "event_ending_time"
                }
            }
            let id: String?
            let properties: Properties?
        }
        let features: LossyArray<Feature>?
    }

    private struct BrightSkyResponse: Decodable {
        struct Alert: Decodable {
            let id: LossyInt?
            let alertId: String?
            let status: String?
            let event: String?
            let eventEn: String?
            let eventDe: String?
            let headlineEn: String?
            let headlineDe: String?
            let descriptionEn: String?
            let descriptionDe: String?
            let severity: String?
            let onset: String?
            let expires: String?

            enum CodingKeys: String, CodingKey {
                case id, status, event, severity, onset, expires
                case alertId = "alert_id"
                case eventEn = "event_en"
                case eventDe = "event_de"
                case headlineEn = "headline_en"
                case headlineDe = "headline_de"
                case descriptionEn = "description_en"
                case descriptionDe = "description_de"
            }
        }
        let alerts: LossyArray<Alert>?
    }

    private static let nonActualCAPStatuses: Set<String> = ["test", "draft", "exercise", "system"]

    private static func isSuppressedStatus(_ status: String?) -> Bool {
        guard let normalized = status?.trimmingCharacters(in: .whitespacesAndNewlines).lowercased(),
              !normalized.isEmpty else { return false }
        return nonActualCAPStatuses.contains(normalized)
    }

    static func parse(provider: OfficialWarningProvider, data: Data, now: Date = Date()) -> [WeatherAdvisory] {
        (try? parseStrict(provider: provider, data: data, now: now)) ?? []
    }

    /// Strict parser that throws on captive-portal HTML, malformed JSON, or error JSON objects lacking
    /// the expected `features`/`alerts` collection, so callers never overwrite cached active warnings
    /// with an empty list on transient proxy/server errors.
    static func parseStrict(provider: OfficialWarningProvider, data: Data, now: Date = Date()) throws -> [WeatherAdvisory] {
        if NetworkSecurity.isCaptivePortalHTML(contentType: nil, data: data) {
            throw SevereWeatherParseError.captivePortalHTML
        }
        switch provider {
        case .nws: return try parseNWSStrict(data, now: now)
        case .metNorway: return try parseMetNorwayStrict(data, now: now)
        case .brightSkyDWD: return try parseBrightSkyStrict(data, now: now)
        }
    }

    static func parseNWS(_ data: Data, now: Date = Date()) -> [WeatherAdvisory] {
        (try? parseNWSStrict(data, now: now)) ?? []
    }

    private static func parseNWSStrict(_ data: Data, now: Date = Date()) throws -> [WeatherAdvisory] {
        let clean = NetworkSecurity.stripUTF8BOM(data)
        let decoded = try JSONDecoder().decode(GeoJSONResponse.self, from: clean)
        guard let features = decoded.features?.elements else {
            throw SevereWeatherParseError.invalidPayload
        }
        return features.compactMap { feature in
            guard let p = feature.properties else { return nil }
            if isSuppressedStatus(p.status) { return nil }
            guard let severity = mapCAPSeverity(p.severity) else { return nil }
            let title = nonEmpty(p.event) ?? nonEmpty(p.headline)
            guard let title else { return nil }
            let onset = p.onset.flatMap(parseISO8601) ?? p.effective.flatMap(parseISO8601)
            let expires = p.ends.flatMap(parseISO8601) ?? p.expires.flatMap(parseISO8601)
            if let expires, expires <= now { return nil }
            if let onset, let expires, expires <= onset { return nil }
            let summary: String = {
                if let h = nonEmpty(p.headline), h.caseInsensitiveCompare(title) != .orderedSame { return h }
                return nonEmpty(p.senderName) ?? "Official NWS advisory"
            }()
            let descParts = [nonEmpty(p.description), nonEmpty(p.instruction)].compactMap { $0 }
            let rawID = nonEmpty(p.id) ?? nonEmpty(feature.id) ?? "\(title):\(onset?.timeIntervalSince1970 ?? 0)"
            return WeatherAdvisory(
                id: "nws:\(rawID)",
                kind: .official,
                severity: severity,
                title: title,
                summary: summary,
                description: descParts.isEmpty ? nil : descParts.joined(separator: "\n\n"),
                source: "NWS",
                onset: onset,
                expires: expires,
                peakHourIndex: nil,
                isOfficial: true
            )
        }
    }

    static func parseMetNorway(_ data: Data, now: Date = Date()) -> [WeatherAdvisory] {
        (try? parseMetNorwayStrict(data, now: now)) ?? []
    }

    private static func parseMetNorwayStrict(_ data: Data, now: Date = Date()) throws -> [WeatherAdvisory] {
        let clean = NetworkSecurity.stripUTF8BOM(data)
        let decoded = try JSONDecoder().decode(GeoJSONResponse.self, from: clean)
        guard let features = decoded.features?.elements else {
            throw SevereWeatherParseError.invalidPayload
        }
        return features.compactMap { feature in
            guard let p = feature.properties else { return nil }
            if isSuppressedStatus(p.status) { return nil }
            guard let severity = mapCAPSeverity(p.severity)
                ?? mapAwarenessLevel(p.awarenessLevel ?? p.awarenessLevelSnake) else { return nil }
            guard let title = nonEmpty(p.eventAwarenessName)
                ?? nonEmpty(p.eventAwarenessNameSnake)
                ?? nonEmpty(p.event) else { return nil }
            let expires = p.eventEndingTime.flatMap(parseISO8601)
                ?? p.eventEndingTimeSnake.flatMap(parseISO8601)
                ?? p.expires.flatMap(parseISO8601)
            if let expires, expires <= now { return nil }
            let onset = p.onset.flatMap(parseISO8601)
            if let onset, let expires, expires <= onset { return nil }
            let summary = nonEmpty(p.headline)
                ?? nonEmpty(p.description).map { String($0.split(separator: "\n").first ?? "").prefix(140) }.map(String.init)
                ?? "Official MET Norway warning"
            let rawID = nonEmpty(p.id) ?? nonEmpty(feature.id) ?? "\(title):\(onset?.timeIntervalSince1970 ?? 0)"
            return WeatherAdvisory(
                id: "metno:\(rawID)",
                kind: .official,
                severity: severity,
                title: title,
                summary: summary,
                description: nonEmpty(p.description),
                source: "MET Norway",
                onset: onset,
                expires: expires,
                peakHourIndex: nil,
                isOfficial: true
            )
        }
    }

    static func parseBrightSky(_ data: Data, now: Date = Date()) -> [WeatherAdvisory] {
        (try? parseBrightSkyStrict(data, now: now)) ?? []
    }

    private static func parseBrightSkyStrict(_ data: Data, now: Date = Date()) throws -> [WeatherAdvisory] {
        let clean = NetworkSecurity.stripUTF8BOM(data)
        let decoded = try JSONDecoder().decode(BrightSkyResponse.self, from: clean)
        guard let alerts = decoded.alerts?.elements else {
            throw SevereWeatherParseError.invalidPayload
        }
        return alerts.compactMap { alert in
            if isSuppressedStatus(alert.status) { return nil }
            guard let severity = mapCAPSeverity(alert.severity) else { return nil }
            guard let title = nonEmpty(alert.eventEn) ?? nonEmpty(alert.eventDe) ?? nonEmpty(alert.event) else { return nil }
            let onset = alert.onset.flatMap(parseISO8601)
            let expires = alert.expires.flatMap(parseISO8601)
            if let expires, expires <= now { return nil }
            if let onset, let expires, expires <= onset { return nil }
            let summary = nonEmpty(alert.headlineEn) ?? nonEmpty(alert.headlineDe) ?? "Official DWD warning"
            let desc = nonEmpty(alert.descriptionEn) ?? nonEmpty(alert.descriptionDe)
            let rawID = nonEmpty(alert.alertId) ?? alert.id?.value.map(String.init) ?? "\(title):\(onset?.timeIntervalSince1970 ?? 0)"
            return WeatherAdvisory(
                id: "dwd:\(rawID)",
                kind: .official,
                severity: severity,
                title: title,
                summary: summary,
                description: desc,
                source: "DWD",
                onset: onset,
                expires: expires,
                peakHourIndex: nil,
                isOfficial: true
            )
        }
    }

    private static func mapCAPSeverity(_ raw: String?) -> WeatherAdvisorySeverity? {
        switch raw?.trimmingCharacters(in: .whitespacesAndNewlines).lowercased() {
        case "extreme": return .extreme
        case "severe": return .severe
        case "moderate": return .moderate
        default: return nil
        }
    }

    private static func mapAwarenessLevel(_ raw: String?) -> WeatherAdvisorySeverity? {
        guard let text = raw?.trimmingCharacters(in: .whitespacesAndNewlines).lowercased(), !text.isEmpty else {
            return nil
        }
        if text.contains("red") || text.hasPrefix("4") { return .extreme }
        if text.contains("orange") || text.hasPrefix("3") { return .severe }
        if text.contains("yellow") || text.hasPrefix("2") { return .moderate }
        return nil
    }

    private static func nonEmpty(_ text: String?) -> String? {
        let trimmed = text?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
        return trimmed.isEmpty ? nil : trimmed
    }

    private static let isoLock = NSLock()
    private static let isoFractional: ISO8601DateFormatter = {
        let f = ISO8601DateFormatter()
        f.formatOptions = [.withInternetDateTime, .withFractionalSeconds]
        return f
    }()
    private static let isoPlain: ISO8601DateFormatter = {
        let f = ISO8601DateFormatter()
        f.formatOptions = [.withInternetDateTime]
        return f
    }()

    static func parseISO8601(_ value: String) -> Date? {
        var trimmed = value.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return nil }
        // Normalize colonless numeric UTC offsets (e.g. "+0000", "-0500") for ISO8601DateFormatter compatibility.
        if trimmed.count >= 5 {
            let tailStart = trimmed.index(trimmed.endIndex, offsetBy: -5)
            let sign = trimmed[tailStart]
            let digits = trimmed[trimmed.index(after: tailStart)...]
            if (sign == "+" || sign == "-"), digits.count == 4, digits.allSatisfy(\.isASCII), digits.allSatisfy(\.isNumber) {
                let splitIdx = trimmed.index(tailStart, offsetBy: 3)
                trimmed.insert(":", at: splitIdx)
            }
        }
        isoLock.lock()
        defer { isoLock.unlock() }
        if let date = isoFractional.date(from: trimmed) { return date }
        return isoPlain.date(from: trimmed)
    }
}
