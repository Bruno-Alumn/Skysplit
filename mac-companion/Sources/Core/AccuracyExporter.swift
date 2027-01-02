// SPDX-License-Identifier: LGPL-3.0-only
import Foundation

enum AccuracyExportFormat: String, CaseIterable, Sendable {
    case csv
    case json

    var fileExtension: String { rawValue }
    var label: String { rawValue.uppercased() }
}

private struct AccuracyExportCity: Codable {
    let id: String
    let name: String
    let latitude: Double
    let longitude: Double
    let timeZone: String
}

private struct AccuracyExportLead: Codable {
    let leadHours: Int
    let sampleCount: Int
    let score: Double?
}

private struct AccuracyExportModel: Codable {
    let modelId: String
    let displayName: String
    let rank: Int?
    let sampleCount: Int
    let overallScore: Double
    let temperatureScore: Double?
    let rainScore: Double?
    let windScore: Double?
    let temperatureMaeC: Double?
    let temperatureBiasC: Double?
    let windMaeMs: Double?
    let windBiasMs: Double?
    let rainHitRatePct: Double?
    let tendency: String?
    let leads: [AccuracyExportLead]
}

private struct AccuracyExportBucket: Codable {
    let utcDate: String
    let modelId: String
    let leadHours: Int
    let sampleCount: Int
    let temperatureCount: Int
    let temperatureMaeC: Double?
    let temperatureBiasC: Double?
    let windCount: Int
    let windMaeMs: Double?
    let windBiasMs: Double?
    let rainCount: Int
    let rainHits: Int
    let rainFalseAlarms: Int
    let rainHitRatePct: Double?
}

private struct AccuracyExportPayload: Codable {
    let schemaVersion: Int
    let exportedAtUtc: String
    let city: AccuracyExportCity?
    let windowDays: Int
    let selectedMetric: String
    let pendingSnapshots: Int
    let models: [AccuracyExportModel]
    let dailyBuckets: [AccuracyExportBucket]
}

/// Pure RFC-4180 CSV and structured JSON serializer for per-city accuracy verification data.
/// Schema-identical to Android `AccuracyExporter.kt`.
enum AccuracyExporter {
    private static let csvHeader =
        "record_type,city,window_days,model_id,model_name,utc_date,lead_hours,rank,"
        + "sample_count,overall_score,temp_score,rain_score,wind_score,"
        + "temp_mae_c,temp_bias_c,wind_mae_ms,wind_bias_ms,rain_hit_rate_pct,rain_false_alarms,tendency"

    /// Pure numeric CSV column indices matching `csvHeader` that may legitimately hold bare negative decimals (`-0.850`).
    private static let numericColumnIndices: Set<Int> = [2, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15, 16, 17, 18]

    static func suggestedFilename(
        cityName: String,
        format: AccuracyExportFormat,
        exportedAt: Date = Date()
    ) -> String {
        let folded = cityName
            .folding(options: [.diacriticInsensitive, .caseInsensitive, .widthInsensitive], locale: Locale(identifier: "en_US_POSIX"))
            .lowercased()
        var slug = ""
        var prevDash = false
        for scalar in folded.unicodeScalars {
            if (scalar.value >= 97 && scalar.value <= 122) || (scalar.value >= 48 && scalar.value <= 57) {
                slug.unicodeScalars.append(scalar)
                prevDash = false
            } else if !prevDash && !slug.isEmpty {
                slug.append("-")
                prevDash = true
            }
        }
        let trimmed = String(slug.prefix(36)).trimmingCharacters(in: CharacterSet(charactersIn: "-"))
        let name = trimmed.isEmpty ? "city" : trimmed
        return "skysplit-accuracy-\(name)-\(formatUTCDate(exportedAt)).\(format.fileExtension)"
    }

    /// The buckets have the IDs of the export, which are the same in all apps.
    private static func sanitizedMergedBuckets(_ buckets: [AccuracyBucket]) -> [AccuracyBucket] {
        var merged: [AccuracyBucket] = []
        var indices: [String: Int] = [:]
        for bucket in buckets where !bucket.modelID.isEmpty && bucket.leadHours > 0 {
            let safeSamples = max(bucket.sampleCount, 0)
            let tempCount = (bucket.temperatureCount > 0 && bucket.temperatureErrorSum.isFinite && bucket.temperatureErrorSum >= 0) ? bucket.temperatureCount : 0
            let tempErr = tempCount > 0 ? bucket.temperatureErrorSum : 0.0
            let tempBias = (tempCount > 0 && bucket.temperatureBiasSum.isFinite) ? min(max(bucket.temperatureBiasSum, -tempErr), tempErr) : 0.0
            let windCount = (bucket.windCount > 0 && bucket.windErrorSum.isFinite && bucket.windErrorSum >= 0) ? bucket.windCount : 0
            let windErr = windCount > 0 ? bucket.windErrorSum : 0.0
            let windBias = (windCount > 0 && bucket.windBiasSum.isFinite) ? min(max(bucket.windBiasSum, -windErr), windErr) : 0.0
            let rainCount = max(bucket.rainCount, 0)
            let rainHits = min(max(bucket.rainHits, 0), rainCount)
            let rainFalseAlarms = min(max(bucket.rainFalseAlarms, 0), max(rainCount - rainHits, 0))
            let wireID = canonicalWireID(bucket.modelID)
            let clean = AccuracyBucket(
                modelID: wireID,
                day: bucket.day,
                leadHours: bucket.leadHours,
                sampleCount: safeSamples,
                temperatureCount: tempCount,
                temperatureErrorSum: tempErr,
                windCount: windCount,
                windErrorSum: windErr,
                rainCount: rainCount,
                rainHits: rainHits,
                temperatureBiasSum: tempBias,
                windBiasSum: windBias,
                rainFalseAlarms: rainFalseAlarms
            )
            let key = "\(wireID)|\(clean.day)|\(clean.leadHours)"
            if let existing = indices[key] {
                merged[existing] = merged[existing] + clean
            } else {
                indices[key] = merged.count
                merged.append(clean)
            }
        }
        return merged.sorted { a, b in
            if a.day != b.day { return a.day < b.day }
            if a.modelID != b.modelID { return a.modelID < b.modelID }
            return a.leadHours < b.leadHours
        }
    }

    static func exportCSV(
        city: City?,
        report: AccuracyReport,
        history: AccuracyHistory,
        formatter: UnitFormatter = UnitFormatter()
    ) -> String {
        let cityLabel = city?.name ?? ""
        let windowDays = String(AccuracyEngine.windowInDays)
        var lines = [csvHeader]

        for model in report.models {
            let catalog = WeatherModel.named(model.modelID)
            let wireID = canonicalWireID(model.modelID)
            let displayName = catalog?.name ?? model.modelID
            let tendency = tendencySummary(for: model, formatter: formatter)

            lines.append(csvRow([
                "model_summary",
                cityLabel,
                windowDays,
                wireID,
                displayName,
                "",
                "",
                model.rank.map(String.init) ?? "",
                String(max(model.sampleCount, 0)),
                fmt(model.score, 2),
                fmt(model.criterionScores[.temperature], 2),
                fmt(model.criterionScores[.rain], 2),
                fmt(model.criterionScores[.wind], 2),
                fmt(model.temperatureError, 3),
                fmt(model.temperatureBias, 3),
                fmt(model.windError, 3),
                fmt(model.windBias, 3),
                fmt(model.rainHitRate, 2),
                "",
                tendency ?? "",
            ]))

            for lead in model.leads {
                lines.append(csvRow([
                    "lead_summary",
                    cityLabel,
                    windowDays,
                    wireID,
                    displayName,
                    "",
                    String(lead.leadHours),
                    "",
                    String(max(lead.sampleCount, 0)),
                    fmt(lead.score, 2),
                    "", "", "", "", "", "", "", "", "", "",
                ]))
            }
        }

        let sortedBuckets = sanitizedMergedBuckets(history.buckets)

        for bucket in sortedBuckets {
            let wireID = bucket.modelID
            let displayName = WeatherModel.catalog.first { canonicalWireID($0.id) == wireID }?.name ?? wireID
            let tempMae = bucket.temperatureCount > 0 ? bucket.temperatureErrorSum / Double(bucket.temperatureCount) : nil
            let tempBias = bucket.temperatureCount > 0 ? bucket.temperatureBiasSum / Double(bucket.temperatureCount) : nil
            let windMae = bucket.windCount > 0 ? bucket.windErrorSum / Double(bucket.windCount) : nil
            let windBias = bucket.windCount > 0 ? bucket.windBiasSum / Double(bucket.windCount) : nil
            let rainHit = bucket.rainCount > 0 ? Double(bucket.rainHits) * 100.0 / Double(bucket.rainCount) : nil

            lines.append(csvRow([
                "daily_bucket",
                cityLabel,
                windowDays,
                wireID,
                displayName,
                formatUTCDay(bucket.day),
                String(bucket.leadHours),
                "",
                String(bucket.sampleCount),
                "", "", "", "",
                fmt(tempMae, 3),
                fmt(tempBias, 3),
                fmt(windMae, 3),
                fmt(windBias, 3),
                fmt(rainHit, 2),
                bucket.rainCount > 0 ? String(bucket.rainFalseAlarms) : "",
                "",
            ]))
        }

        return lines.joined(separator: "\r\n") + "\r\n"
    }

    static func exportJSON(
        city: City?,
        report: AccuracyReport,
        history: AccuracyHistory,
        selectedMetric: AccuracyMetric = .overall,
        formatter: UnitFormatter = UnitFormatter(),
        exportedAt: Date = Date()
    ) -> String {
        let exportCity = city.map {
            AccuracyExportCity(
                id: AccuracyStore.key(latitude: $0.latitude, longitude: $0.longitude),
                name: $0.name,
                latitude: $0.latitude.isFinite ? $0.latitude : 0.0,
                longitude: $0.longitude.isFinite ? $0.longitude : 0.0,
                timeZone: $0.timeZoneID ?? "UTC"
            )
        }
        let models = report.models.map { model in
            let catalog = WeatherModel.named(model.modelID)
            return AccuracyExportModel(
                modelId: canonicalWireID(model.modelID),
                displayName: catalog?.name ?? model.modelID,
                rank: model.rank,
                sampleCount: max(model.sampleCount, 0),
                overallScore: roundTo(model.score, 2) ?? 0.0,
                temperatureScore: model.criterionScores[.temperature].flatMap { roundTo($0, 2) },
                rainScore: model.criterionScores[.rain].flatMap { roundTo($0, 2) },
                windScore: model.criterionScores[.wind].flatMap { roundTo($0, 2) },
                temperatureMaeC: model.temperatureError.flatMap { roundTo($0, 3) },
                temperatureBiasC: model.temperatureBias.flatMap { roundTo($0, 3) },
                windMaeMs: model.windError.flatMap { roundTo($0, 3) },
                windBiasMs: model.windBias.flatMap { roundTo($0, 3) },
                rainHitRatePct: model.rainHitRate.flatMap { roundTo($0, 2) },
                tendency: tendencySummary(for: model, formatter: formatter),
                leads: model.leads.map { lead in
                    AccuracyExportLead(
                        leadHours: lead.leadHours,
                        sampleCount: max(lead.sampleCount, 0),
                        score: lead.score.flatMap { roundTo($0, 2) }
                    )
                }
            )
        }
        let buckets = sanitizedMergedBuckets(history.buckets)
            .map { bucket in
                AccuracyExportBucket(
                    utcDate: formatUTCDay(bucket.day),
                    modelId: bucket.modelID,
                    leadHours: bucket.leadHours,
                    sampleCount: bucket.sampleCount,
                    temperatureCount: bucket.temperatureCount,
                    temperatureMaeC: bucket.temperatureCount > 0 ? roundTo(bucket.temperatureErrorSum / Double(bucket.temperatureCount), 3) : nil,
                    temperatureBiasC: bucket.temperatureCount > 0 ? roundTo(bucket.temperatureBiasSum / Double(bucket.temperatureCount), 3) : nil,
                    windCount: bucket.windCount,
                    windMaeMs: bucket.windCount > 0 ? roundTo(bucket.windErrorSum / Double(bucket.windCount), 3) : nil,
                    windBiasMs: bucket.windCount > 0 ? roundTo(bucket.windBiasSum / Double(bucket.windCount), 3) : nil,
                    rainCount: bucket.rainCount,
                    rainHits: bucket.rainHits,
                    rainFalseAlarms: bucket.rainFalseAlarms,
                    rainHitRatePct: bucket.rainCount > 0 ? roundTo(Double(bucket.rainHits) * 100.0 / Double(bucket.rainCount), 2) : nil
                )
            }

        let payload = AccuracyExportPayload(
            schemaVersion: 1,
            exportedAtUtc: formatISOUTC(exportedAt),
            city: exportCity,
            windowDays: AccuracyEngine.windowInDays,
            selectedMetric: selectedMetric.rawValue,
            pendingSnapshots: history.pending.count,
            models: models,
            dailyBuckets: buckets
        )

        let encoder = JSONEncoder()
        encoder.outputFormatting = [.prettyPrinted, .sortedKeys]
        guard let data = try? encoder.encode(payload),
              let text = String(data: data, encoding: .utf8)
        else { return "{}" }
        return text
    }

    /// RFC-4180 escaping with spreadsheet formula-injection neutralization (`=`, `+`, `-`, `@`, `\t`, `\r`, `\n`),
    /// inspecting `unicodeScalars` so CRLF (`\r\n`) grapheme clusters and Unicode whitespace/invisible prefixes
    /// never bypass quoting or neutralization. Parity-aligned with Android `AccuracyExporter.kt`.
    static func escapeCSVField(_ value: String, allowSignedNumber: Bool = false) -> String {
        let neutralized = neutralizeFormula(value, allowSignedNumber: allowSignedNumber)
        let needsQuoting = neutralized.unicodeScalars.contains { scalar in
            scalar == "," || scalar == "\"" || scalar == "\n" || scalar == "\r"
        }
        if needsQuoting {
            return "\"" + neutralized.replacingOccurrences(of: "\"", with: "\"\"") + "\""
        }
        return neutralized
    }

    private static func isIgnorableLeadingScalar(_ scalar: UnicodeScalar) -> Bool {
        if CharacterSet.whitespacesAndNewlines.contains(scalar) || CharacterSet.controlCharacters.contains(scalar) {
            return true
        }
        switch scalar.value {
        case 0x00AD, 0x061C, 0x180E, 0x200B...0x200F, 0x202A...0x202E, 0x2060...0x206F, 0xFEFF:
            return true
        default:
            return false
        }
    }

    private static func neutralizeFormula(_ value: String, allowSignedNumber: Bool) -> String {
        let scalars = value.unicodeScalars
        guard !scalars.isEmpty else { return value }
        if allowSignedNumber && isSignedDecimalNumber(value) {
            return value
        }
        for scalar in scalars {
            if scalar == "\t" || scalar == "\r" || scalar == "\n" || scalar.value == 0x000B || scalar.value == 0x000C {
                return "'" + value
            }
            if isIgnorableLeadingScalar(scalar) {
                continue
            }
            if scalar == "=" || scalar == "+" || scalar == "-" || scalar == "@" {
                return "'" + value
            }
            return value
        }
        return value
    }

    /// Strictly matches `^-?\d+(?:\.\d+)?$` (matching Android `SIGNED_NUMBER_REGEX`).
    private static func isSignedDecimalNumber(_ value: String) -> Bool {
        var idx = value.startIndex
        if idx < value.endIndex && value[idx] == "-" {
            idx = value.index(after: idx)
        }
        var intDigits = 0
        var seenDot = false
        var fracDigits = 0
        while idx < value.endIndex {
            let ch = value[idx]
            if ch >= "0" && ch <= "9" {
                if seenDot { fracDigits += 1 } else { intDigits += 1 }
            } else if ch == "." && !seenDot {
                seenDot = true
            } else {
                return false
            }
            idx = value.index(after: idx)
        }
        if seenDot { return intDigits > 0 && fracDigits > 0 }
        return intDigits > 0
    }

    private static func csvRow(_ fields: [String]) -> String {
        fields.enumerated().map { index, value in
            escapeCSVField(value, allowSignedNumber: numericColumnIndices.contains(index))
        }.joined(separator: ",")
    }

    private static func canonicalWireID(_ modelID: String) -> String {
        switch modelID {
        case "ecmwf_ifs025": return "ecmwf_ifs"
        case "gfs_seamless": return "gfs"
        case "icon_seamless": return "icon"
        case "meteofrance_seamless": return "meteofrance"
        case "gem_seamless": return "gem"
        default: return modelID
        }
    }

    private static func tendencySummary(for model: ModelAccuracy, formatter: UnitFormatter) -> String? {
        let notes = model.tendencies.map { AccuracyLabels.note(for: $0, formatter: formatter) }
        return notes.isEmpty ? nil : notes.joined(separator: " · ")
    }

    private static func fmt(_ value: Double?, _ decimals: Int) -> String {
        guard let value, let rounded = roundTo(value, decimals) else { return "" }
        return String(format: "%.\(decimals)f", locale: Locale(identifier: "en_US_POSIX"), rounded)
    }

    private static func roundTo(_ value: Double, _ decimals: Int) -> Double? {
        guard value.isFinite else { return nil }
        let scale = pow(10.0, Double(decimals))
        let rounded = (value * scale).rounded() / scale
        guard rounded.isFinite else { return nil }
        return rounded == 0 ? 0.0 : rounded
    }

    private static let formatterLock = NSLock()

    private static let utcDateFormatter: DateFormatter = {
        let f = DateFormatter()
        f.dateFormat = "yyyy-MM-dd"
        f.locale = Locale(identifier: "en_US_POSIX")
        f.timeZone = TimeZone(secondsFromGMT: 0)
        return f
    }()

    private static let isoUTCFormatter: DateFormatter = {
        let f = DateFormatter()
        f.dateFormat = "yyyy-MM-dd'T'HH:mm:ss'Z'"
        f.locale = Locale(identifier: "en_US_POSIX")
        f.timeZone = TimeZone(secondsFromGMT: 0)
        return f
    }()

    private static func formatUTCDay(_ day: Int) -> String {
        formatUTCDate(Date(timeIntervalSince1970: Double(day) * 86_400))
    }

    private static func formatUTCDate(_ date: Date) -> String {
        formatterLock.lock()
        defer { formatterLock.unlock() }
        return utcDateFormatter.string(from: date)
    }

    private static func formatISOUTC(_ date: Date) -> String {
        formatterLock.lock()
        defer { formatterLock.unlock() }
        return isoUTCFormatter.string(from: date)
    }
}
