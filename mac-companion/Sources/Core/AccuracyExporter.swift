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

    static func suggestedFilename(
        cityName: String,
        format: AccuracyExportFormat,
        exportedAt: Date = Date()
    ) -> String {
        let lowered = cityName.lowercased()
        var slug = ""
        var prevDash = false
        for scalar in lowered.unicodeScalars {
            if (scalar.value >= 97 && scalar.value <= 122) || (scalar.value >= 48 && scalar.value <= 57) {
                slug.unicodeScalars.append(scalar)
                prevDash = false
            } else if !prevDash && !slug.isEmpty {
                slug.append("-")
                prevDash = true
            }
        }
        let clean = String(slug.trimmingCharacters(in: CharacterSet(charactersIn: "-")).prefix(36))
        let name = clean.isEmpty ? "city" : clean
        return "skysplit-accuracy-\(name)-\(formatUTCDate(exportedAt)).\(format.fileExtension)"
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
                String(model.sampleCount),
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
                    String(lead.sampleCount),
                    fmt(lead.score, 2),
                    "", "", "", "", "", "", "", "", "", "",
                ]))
            }
        }

        let sortedBuckets = history.buckets.sorted { a, b in
            if a.day != b.day { return a.day < b.day }
            if a.modelID != b.modelID { return a.modelID < b.modelID }
            return a.leadHours < b.leadHours
        }

        for bucket in sortedBuckets {
            let catalog = WeatherModel.named(bucket.modelID)
            let wireID = canonicalWireID(bucket.modelID)
            let displayName = catalog?.name ?? bucket.modelID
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
                latitude: $0.latitude,
                longitude: $0.longitude,
                timeZone: $0.timeZoneID ?? "UTC"
            )
        }
        let models = report.models.map { model in
            let catalog = WeatherModel.named(model.modelID)
            return AccuracyExportModel(
                modelId: canonicalWireID(model.modelID),
                displayName: catalog?.name ?? model.modelID,
                rank: model.rank,
                sampleCount: model.sampleCount,
                overallScore: roundTo(model.score, 2),
                temperatureScore: model.criterionScores[.temperature].map { roundTo($0, 2) },
                rainScore: model.criterionScores[.rain].map { roundTo($0, 2) },
                windScore: model.criterionScores[.wind].map { roundTo($0, 2) },
                temperatureMaeC: model.temperatureError.map { roundTo($0, 3) },
                temperatureBiasC: model.temperatureBias.map { roundTo($0, 3) },
                windMaeMs: model.windError.map { roundTo($0, 3) },
                windBiasMs: model.windBias.map { roundTo($0, 3) },
                rainHitRatePct: model.rainHitRate.map { roundTo($0, 2) },
                tendency: tendencySummary(for: model, formatter: formatter),
                leads: model.leads.map { lead in
                    AccuracyExportLead(
                        leadHours: lead.leadHours,
                        sampleCount: lead.sampleCount,
                        score: lead.score.map { roundTo($0, 2) }
                    )
                }
            )
        }
        let buckets = history.buckets
            .sorted { a, b in
                if a.day != b.day { return a.day < b.day }
                if a.modelID != b.modelID { return a.modelID < b.modelID }
                return a.leadHours < b.leadHours
            }
            .map { bucket in
                AccuracyExportBucket(
                    utcDate: formatUTCDay(bucket.day),
                    modelId: canonicalWireID(bucket.modelID),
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

    static func escapeCSVField(_ value: String) -> String {
        if value.contains(",") || value.contains("\"") || value.contains("\n") || value.contains("\r") {
            return "\"" + value.replacingOccurrences(of: "\"", with: "\"\"") + "\""
        }
        return value
    }

    private static func csvRow(_ fields: [String]) -> String {
        fields.map(escapeCSVField).joined(separator: ",")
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
        guard let value, value.isFinite else { return "" }
        return String(format: "%.\(decimals)f", locale: Locale(identifier: "en_US_POSIX"), value)
    }

    private static func roundTo(_ value: Double, _ decimals: Int) -> Double {
        let scale = pow(10.0, Double(decimals))
        return (value * scale).rounded() / scale
    }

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
        utcDateFormatter.string(from: date)
    }

    private static func formatISOUTC(_ date: Date) -> String {
        isoUTCFormatter.string(from: date)
    }
}
