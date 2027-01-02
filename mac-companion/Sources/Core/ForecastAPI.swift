// SPDX-License-Identifier: LGPL-3.0-only
import Foundation

/// Requests and answers of the three services. None of them needs a key.
enum ForecastAPI {
    /// MET Norway rejects requests that don't say who they come from.
    static let userAgent = "SkysplitBar/1.0 (+https://github.com/Bruno-Alumn/Skysplit)"

    /// Days are UTC ones: one more than what `DailyOutlook` shows, for cities where tomorrow has already begun.
    static let forecastDays = DailyOutlook.daysAfterToday + 2

    private static let openMeteoHourly = [
        "temperature_2m", "apparent_temperature", "dew_point_2m",
        "precipitation", "precipitation_probability", "cloud_cover",
        "relative_humidity_2m", "wind_speed_10m", "wind_direction_10m", "wind_gusts_10m",
        "pressure_msl", "uv_index", "weather_code",
    ]

    /// Maximum geocoding query length accepted before hitting Open-Meteo.
    static let maxGeocodingQueryLength = 120

    /// Truncating avoids being throttled, and gives more privacy. That's about 10 m.
    /// MET Norway doesn't accept more decimals anyway.
    static func truncated(_ coordinate: Double) -> Double {
        guard coordinate.isFinite else { return 0 }
        let rounded = (coordinate * 10_000).rounded() / 10_000
        return rounded == 0 ? 0 : rounded
    }

    /// Normalizes a user-entered city search string: strips zero-width/BOM and control characters,
    /// collapses whitespace runs, applies NFC normalization for diacritic consistency, and caps length.
    static func sanitizeGeocodingQuery(_ raw: String) -> String {
        let zeroWidthScalars: Set<UInt32> = [0x200B, 0x200C, 0x200D, 0x2060, 0xFEFF]
        var filteredScalars: [UnicodeScalar] = []
        filteredScalars.reserveCapacity(raw.unicodeScalars.count)
        for scalar in raw.unicodeScalars {
            if zeroWidthScalars.contains(scalar.value) { continue }
            if CharacterSet.controlCharacters.contains(scalar) || CharacterSet.newlines.contains(scalar) {
                filteredScalars.append(UnicodeScalar(32))
            } else {
                filteredScalars.append(scalar)
            }
        }
        let collapsed = String(String.UnicodeScalarView(filteredScalars))
            .split(whereSeparator: \.isWhitespace)
            .joined(separator: " ")
            .precomposedStringWithCanonicalMapping
        if collapsed.count <= maxGeocodingQueryLength {
            return collapsed
        }
        return String(collapsed.prefix(maxGeocodingQueryLength)).trimmingCharacters(in: .whitespaces)
    }

    /// Structured geocoding fallback plan matching Android's `ForecastClient.searchCities`:
    /// tries the primary query first, then comma-stripped base city (with qualifier post-filtering),
    /// then diacritic-folded ASCII fallback when accented queries return no hits.
    struct GeocodingSearchPlan: Equatable, Sendable {
        let primary: String
        let baseQuery: String?
        let qualifier: String?
        let foldedFallback: String?
    }

    static func geocodingSearchPlan(for raw: String) -> GeocodingSearchPlan? {
        let primary = sanitizeGeocodingQuery(raw)
        guard primary.count >= 2 else { return nil }

        var baseQuery: String?
        var qualifier: String?
        let commaSeparators: Set<Character> = [",", "\u{060C}", "\u{3001}", "\u{FF0C}"]
        if let comma = primary.firstIndex(where: { commaSeparators.contains($0) }) {
            let head = sanitizeGeocodingQuery(String(primary[..<comma]))
            let tail = sanitizeGeocodingQuery(String(primary[primary.index(after: comma)...]))
            if head.count >= 2, head != primary {
                baseQuery = head
                if !tail.isEmpty { qualifier = tail }
            }
        }

        let foldTarget = baseQuery ?? primary
        let folded = sanitizeGeocodingQuery(
            foldTarget.folding(options: [.diacriticInsensitive, .widthInsensitive], locale: Locale(identifier: "en_US_POSIX"))
        )
        let foldedFallback: String? = (folded.count >= 2 && folded.lowercased() != foldTarget.lowercased() && folded.lowercased() != primary.lowercased())
            ? folded
            : nil

        return GeocodingSearchPlan(
            primary: primary,
            baseQuery: baseQuery,
            qualifier: qualifier,
            foldedFallback: foldedFallback
        )
    }

    /// Filters geocoding hits by a comma-separated region/country qualifier (e.g. `"California"`, `"ES"`, `"Portugal"`).
    /// Falls back to unfiltered hits if none match so valid results are never hidden.
    static func filterGeocodingResults(_ cities: [City], qualifier: String?) -> [City] {
        guard let qualifier, !cities.isEmpty else { return cities }
        let commaSeparators: Set<Character> = [",", "\u{060C}", "\u{3001}", "\u{FF0C}"]
        let tokens = qualifier
            .split(whereSeparator: { commaSeparators.contains($0) || $0.isWhitespace })
            .map { City.normalizedText(String($0)) }
            .filter { !$0.isEmpty }
        guard !tokens.isEmpty else { return cities }

        func matchesToken(_ city: City, token: String) -> Bool {
            let haystack = City.normalizedText(
                [city.region, city.country, city.countryCode].compactMap { $0 }.joined(separator: " ")
            )
            guard !haystack.isEmpty else { return false }
            if token.count == 2 {
                if let code = city.countryCode?.lowercased(), code == token {
                    return true
                }
                let words = haystack.split { $0 == " " || $0 == "-" || $0 == "/" || $0 == "," }
                // "CA", "WA" and "OH" start the name of their state, "KY" and "GA" are the first and the last letter.
                return words.contains { $0.hasPrefix(token) || ($0.first == token.first && $0.last == token.last) }
            }
            return haystack.contains(token)
        }

        let allMatched = cities.filter { city in
            tokens.allSatisfy { matchesToken(city, token: $0) }
        }
        if !allMatched.isEmpty { return allMatched }
        let anyMatched = cities.filter { city in
            tokens.contains { matchesToken(city, token: $0) }
        }
        return anyMatched.isEmpty ? cities : anyMatched
    }

    static func openMeteoURL(modelID: String, latitude: Double, longitude: Double) -> URL {
        url("https://api.open-meteo.com/v1/forecast", [
            ("latitude", latitudeString(latitude)),
            ("longitude", longitudeString(longitude)),
            ("hourly", openMeteoHourly.joined(separator: ",")),
            ("models", modelID),
            ("forecast_days", String(forecastDays)),
            ("timeformat", "unixtime"),
            ("timezone", "GMT"),
            ("wind_speed_unit", "ms"),
        ])
    }

    /// What Open-Meteo knows about hours that are over, to verify what models said about them.
    ///
    /// - Parameter pastHours: how far to go back in time.
    static func pastHoursURL(latitude: Double, longitude: Double, pastHours: Int) -> URL {
        url("https://api.open-meteo.com/v1/forecast", [
            ("latitude", latitudeString(latitude)),
            ("longitude", longitudeString(longitude)),
            ("hourly", "temperature_2m,precipitation,wind_speed_10m"),
            ("past_hours", String(min(max(pastHours, 1), maxPastHours))),
            // The rain of an hour is given at the end of it.
            ("forecast_hours", "2"),
            ("timeformat", "unixtime"),
            ("timezone", "GMT"),
            ("wind_speed_unit", "ms"),
        ])
    }

    /// A bit more than what `AccuracyEngine` waits for.
    static let maxPastHours = 96

    static func metNorwayURL(latitude: Double, longitude: Double) -> URL {
        url("https://api.met.no/weatherapi/locationforecast/2.0/compact", [
            ("lat", latitudeString(latitude)),
            ("lon", longitudeString(longitude)),
        ])
    }

    private static let openMeteoAirQualityHourly = [
        "european_aqi", "us_aqi", "pm2_5", "pm10", "ozone",
        "alder_pollen", "birch_pollen", "grass_pollen", "mugwort_pollen", "olive_pollen", "ragweed_pollen",
    ]

    static func airQualityURL(latitude: Double, longitude: Double, forecastDays: Int = 3) -> URL {
        url("https://air-quality-api.open-meteo.com/v1/air-quality", [
            ("latitude", latitudeString(latitude)),
            ("longitude", longitudeString(longitude)),
            ("hourly", openMeteoAirQualityHourly.joined(separator: ",")),
            ("forecast_days", String(min(max(forecastDays, 1), 5))),
            ("timeformat", "unixtime"),
            ("timezone", "GMT"),
        ])
    }

    static func geocodingURL(query: String, language: String = "en", count: Int = 8) -> URL {
        let cleanQuery = sanitizeGeocodingQuery(query)
        let cleanLang = String(language.trimmingCharacters(in: .whitespacesAndNewlines).lowercased().prefix(8))
        let safeLang = cleanLang.isEmpty ? "en" : cleanLang
        let safeCount = min(max(count, 1), 100)
        return url("https://geocoding-api.open-meteo.com/v1/search", [
            ("name", cleanQuery),
            ("count", String(safeCount)),
            ("language", safeLang),
            ("format", "json"),
        ])
    }

    static func officialWarningsEndpoint(for city: City) -> OfficialWarningEndpoint? {
        guard city.hasValidCoordinates,
              let code = city.countryCode?.trimmingCharacters(in: .whitespacesAndNewlines).uppercased(),
              !code.isEmpty else { return nil }
        switch code {
        case "US", "PR", "VI", "GU", "AS", "MP":
            return OfficialWarningEndpoint(
                provider: .nws,
                url: url("https://api.weather.gov/alerts/active", [
                    ("point", "\(latitudeString(city.latitude)),\(longitudeString(city.longitude))"),
                ])
            )
        case "NO", "SJ":
            return OfficialWarningEndpoint(
                provider: .metNorway,
                url: url("https://api.met.no/weatherapi/metalerts/2.0/current.json", [
                    ("lat", latitudeString(city.latitude)),
                    ("lon", longitudeString(city.longitude)),
                ])
            )
        case "DE":
            return OfficialWarningEndpoint(
                provider: .brightSkyDWD,
                url: url("https://api.brightsky.dev/alerts", [
                    ("lat", latitudeString(city.latitude)),
                    ("lon", longitudeString(city.longitude)),
                ])
            )
        default:
            return nil
        }
    }

    static func url(for model: WeatherModel, latitude: Double, longitude: Double) -> URL {
        switch model.source {
        case .openMeteo: return openMeteoURL(modelID: model.id, latitude: latitude, longitude: longitude)
        case .metNorway: return metNorwayURL(latitude: latitude, longitude: longitude)
        case .aemet: return AEMET.geolocationURL(latitude: latitude, longitude: longitude)
        }
    }

    private static func latitudeString(_ value: Double) -> String {
        let clamped = value.isFinite ? min(max(value, -90.0), 90.0) : 0.0
        return String(format: "%.4f", locale: Locale(identifier: "en_US_POSIX"), truncated(clamped))
    }

    private static func longitudeString(_ value: Double) -> String {
        let clamped = value.isFinite ? min(max(value, -180.0), 180.0) : 0.0
        return String(format: "%.4f", locale: Locale(identifier: "en_US_POSIX"), truncated(clamped))
    }

    private static func url(_ base: String, _ query: [(String, String)]) -> URL {
        var components = URLComponents(string: base)!
        components.queryItems = query.map { URLQueryItem(name: $0.0, value: $0.1) }
        if let encoded = components.percentEncodedQuery, encoded.contains("+") {
            components.percentEncodedQuery = encoded.replacingOccurrences(of: "+", with: "%2B")
        }
        return components.url!
    }
}

enum ForecastParseError: Error, Equatable {
    /// The service answered with an error of its own.
    case rejected(String)
    /// The model doesn't cover the location.
    case noForecast
}

enum ForecastParser {
    static func points(for model: WeatherModel, from data: Data) throws -> [ForecastPoint] {
        switch model.source {
        case .openMeteo: return try openMeteo(data, stepHours: model.stepHours)
        case .metNorway: return try metNorway(data)
        case .aemet: return try AEMET.parseHourlyForecast(data, timeZone: TimeZone(identifier: "Europe/Madrid") ?? .gmt)
        }
    }

    // MARK: - Open-Meteo

    private struct OpenMeteoResponse: Decodable {
        struct Hourly: Decodable {
            let time: [LossyDouble]?
            let temperature: [LossyDouble]?
            let apparentTemperature: [LossyDouble]?
            let dewPoint: [LossyDouble]?
            let precipitation: [LossyDouble]?
            let precipitationProbability: [LossyDouble]?
            let cloudCover: [LossyDouble]?
            let humidity: [LossyDouble]?
            let windSpeed: [LossyDouble]?
            let windDirection: [LossyDouble]?
            let windGusts: [LossyDouble]?
            let pressureMsl: [LossyDouble]?
            let surfacePressure: [LossyDouble]?
            let uvIndex: [LossyDouble]?
            let weatherCode: [LossyInt]?

            enum CodingKeys: String, CodingKey {
                case time
                case temperature = "temperature_2m"
                case apparentTemperature = "apparent_temperature"
                case dewPoint = "dew_point_2m"
                case precipitation
                case precipitationProbability = "precipitation_probability"
                case cloudCover = "cloud_cover"
                case humidity = "relative_humidity_2m"
                case windSpeed = "wind_speed_10m"
                case windDirection = "wind_direction_10m"
                case windGusts = "wind_gusts_10m"
                case pressureMsl = "pressure_msl"
                case surfacePressure = "surface_pressure"
                case uvIndex = "uv_index"
                case weatherCode = "weather_code"
            }
        }

        let hourly: Hourly?
        let error: Bool?
        let reason: String?
    }

    private static let isoLock = NSLock()
    private static let isoPlain: ISO8601DateFormatter = {
        let f = ISO8601DateFormatter()
        f.formatOptions = [.withInternetDateTime]
        return f
    }()
    private static let isoFractional: ISO8601DateFormatter = {
        let f = ISO8601DateFormatter()
        f.formatOptions = [.withInternetDateTime, .withFractionalSeconds]
        return f
    }()

    private static func parseISO8601(_ value: String) -> Date? {
        let trimmed = value.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return nil }
        isoLock.lock()
        defer { isoLock.unlock() }
        return isoPlain.date(from: trimmed) ?? isoFractional.date(from: trimmed)
    }

    private static let negativeZeroTolerance = 1e-6

    private static func finite(_ value: Double?) -> Double? {
        guard let value, value.isFinite else { return nil }
        return value
    }

    /// Rejects physically impossible negatives (`< -1e-6`) as `nil` while clamping `-0.0` / rounding noise `[-1e-6, 0)` to `0.0`.
    private static func nonNegative(_ value: Double?, max upper: Double? = nil) -> Double? {
        guard let value, value.isFinite, value >= -negativeZeroTolerance else { return nil }
        if let upper, value > upper { return nil }
        return max(value, 0)
    }

    /// Physical terrestrial temperature bounds (`-100...70 °C`) rejecting corrupt sentinel payloads.
    private static func validTemperature(_ value: Double?) -> Double? {
        guard let value, value.isFinite, (-100.0...70.0).contains(value) else { return nil }
        return value
    }

    /// Valid WMO weather interpretation code (`0...99`).
    private static func validWMO(_ value: Int?) -> Int? {
        guard let value, (0...99).contains(value) else { return nil }
        return value
    }

    /// Rejects negative percentages (`< -1e-6`) as `nil`, clamps `[-1e-6, 0)` to `0.0`, and caps `> 100` to `100.0`.
    private static func percentage(_ value: Double?) -> Double? {
        guard let value, value.isFinite, value >= -negativeZeroTolerance else { return nil }
        return min(max(value, 0), 100)
    }

    /// Physical sea-level barometric pressure bounds (`800...1100` hPa).
    private static func validPressure(_ value: Double?) -> Double? {
        guard let value, value.isFinite, (800.0...1100.0).contains(value) else { return nil }
        return value
    }

    /// Open-Meteo gives the precipitation of the preceding hour, whereas we want it for the hour that starts.
    ///
    /// - Parameter stepHours: step of the model. Open-Meteo always turns it into an hourly forecast.
    static func openMeteo(_ data: Data, stepHours: Int = 1) throws -> [ForecastPoint] {
        let clean = NetworkSecurity.stripUTF8BOM(data)
        let response = try JSONDecoder().decode(OpenMeteoResponse.self, from: clean)
        if response.error == true {
            throw ForecastParseError.rejected(NetworkSecurity.redactSecrets(response.reason ?? "Unknown error"))
        }
        guard let hourly = response.hourly, let times = hourly.time, !times.isEmpty else {
            throw ForecastParseError.noForecast
        }

        func value(_ values: [LossyDouble]?, _ index: Int) -> Double? {
            guard let values, values.indices.contains(index) else { return nil }
            return finite(values[index].value)
        }

        func intValue(_ values: [LossyInt]?, _ index: Int) -> Int? {
            guard let values, values.indices.contains(index) else { return nil }
            return values[index].value
        }

        struct RawRow {
            let epoch: Int64
            let index: Int
        }

        // Deduplicate by epoch seconds (keeping last valid occurrence at each timestamp) and sort ascending.
        var rowByEpoch: [Int64: RawRow] = [:]
        var precipByEpoch: [Int64: Double] = [:]
        var probByEpoch: [Int64: Double] = [:]
        for (index, rawTime) in times.enumerated() {
            guard let ts = rawTime.value, ts.isFinite else { continue }
            let epoch = Int64(ts.rounded())
            rowByEpoch[epoch] = RawRow(epoch: epoch, index: index)
            if let p = nonNegative(value(hourly.precipitation, index), max: 1000.0) {
                precipByEpoch[epoch] = p
            }
            if let prob = percentage(value(hourly.precipitationProbability, index)) {
                probByEpoch[epoch] = prob
            }
        }

        let sortedRows = rowByEpoch.values.sorted { $0.epoch < $1.epoch }
        let points: [ForecastPoint] = sortedRows.map { row in
            let index = row.index
            let temp = validTemperature(value(hourly.temperature, index))
            let hum = percentage(value(hourly.humidity, index))
            let dp = validTemperature(value(hourly.dewPoint, index)) ?? {
                if let temp, let hum { return Solar.dewPoint(temperature: temp, humidity: hum) }
                return nil
            }()
            // Open-Meteo precipitation/probability at `t + 3600` covers the hour starting at `t`.
            let nextHourEpoch = row.epoch + 3_600
            let shiftedPrecip = precipByEpoch[nextHourEpoch]
            let shiftedProb = probByEpoch[nextHourEpoch]
            return ForecastPoint(
                time: Date(timeIntervalSince1970: Double(row.epoch)),
                temperature: temp,
                apparentTemperature: validTemperature(value(hourly.apparentTemperature, index)),
                dewPoint: dp,
                humidity: hum,
                surfacePressure: validPressure(value(hourly.pressureMsl, index)) ?? validPressure(value(hourly.surfacePressure, index)),
                uvIndex: nonNegative(value(hourly.uvIndex, index), max: 30.0),
                windSpeed: nonNegative(value(hourly.windSpeed, index), max: 150.0),
                windGusts: nonNegative(value(hourly.windGusts, index), max: 150.0),
                windDirection: value(hourly.windDirection, index).map { positiveRemainder($0, 360) },
                precipitation: shiftedPrecip,
                precipitationProbability: shiftedProb,
                cloudCover: percentage(value(hourly.cloudCover, index)),
                weatherCode: validWMO(intValue(hourly.weatherCode, index))
            )
        }
        return try withoutEmptyEnd(points.withPrecipitationSteps(stepHours: stepHours))
    }

    /// What the weather was, hour by hour. The rain of an hour is the one of the next entry, so the last one has none.
    static func observations(_ data: Data) throws -> [HourlyObservation] {
        let clean = NetworkSecurity.stripUTF8BOM(data)
        let response = try JSONDecoder().decode(OpenMeteoResponse.self, from: clean)
        if response.error == true {
            throw ForecastParseError.rejected(NetworkSecurity.redactSecrets(response.reason ?? "Unknown error"))
        }
        guard let hourly = response.hourly, let times = hourly.time, !times.isEmpty else {
            throw ForecastParseError.noForecast
        }

        func value(_ values: [LossyDouble]?, _ index: Int) -> Double? {
            guard let values, values.indices.contains(index) else { return nil }
            return finite(values[index].value)
        }

        var indexByEpoch: [Int64: Int] = [:]
        var precipByEpoch: [Int64: Double] = [:]
        for (index, rawTime) in times.enumerated() {
            guard let ts = rawTime.value, ts.isFinite else { continue }
            let epoch = Int64(ts.rounded())
            indexByEpoch[epoch] = index
            if let p = nonNegative(value(hourly.precipitation, index), max: 1000.0) {
                precipByEpoch[epoch] = p
            }
        }

        return indexByEpoch.keys.sorted().compactMap { epoch in
            guard let index = indexByEpoch[epoch] else { return nil }
            let observation = HourlyObservation(
                time: Date(timeIntervalSince1970: Double(epoch)),
                temperature: validTemperature(value(hourly.temperature, index)),
                windSpeed: nonNegative(value(hourly.windSpeed, index), max: 150.0),
                precipitation: precipByEpoch[epoch + 3_600]
            )
            let isEmpty = observation.temperature == nil && observation.windSpeed == nil
                && observation.precipitation == nil
            return isEmpty ? nil : observation
        }
    }

    // MARK: - MET Norway

    private struct MetNorwayResponse: Decodable {
        struct Properties: Decodable {
            let timeseries: LossyArray<Step>?
        }

        struct Step: Decodable {
            let time: String?
            let data: StepData?
        }

        struct StepData: Decodable {
            let instant: Period?
            let next1Hours: Period?
            let next6Hours: Period?
            let next12Hours: Period?

            enum CodingKeys: String, CodingKey {
                case instant
                case next1Hours = "next_1_hours"
                case next6Hours = "next_6_hours"
                case next12Hours = "next_12_hours"
            }
        }

        struct Period: Decodable {
            struct Summary: Decodable {
                let symbolCode: String?
                enum CodingKeys: String, CodingKey {
                    case symbolCode = "symbol_code"
                }
            }
            let summary: Summary?
            let details: Details?
        }

        struct Details: Decodable {
            let temperature: LossyDouble?
            let dewPoint: LossyDouble?
            let pressure: LossyDouble?
            let humidity: LossyDouble?
            let cloudCover: LossyDouble?
            let windSpeed: LossyDouble?
            let windGusts: LossyDouble?
            let windDirection: LossyDouble?
            let uvIndex: LossyDouble?
            let precipitation: LossyDouble?
            let precipitationProbability: LossyDouble?

            enum CodingKeys: String, CodingKey {
                case temperature = "air_temperature"
                case dewPoint = "dew_point_temperature"
                case pressure = "air_pressure_at_sea_level"
                case humidity = "relative_humidity"
                case cloudCover = "cloud_area_fraction"
                case windSpeed = "wind_speed"
                case windGusts = "wind_speed_of_gust"
                case windDirection = "wind_from_direction"
                case uvIndex = "ultraviolet_index_clear_sky"
                case precipitation = "precipitation_amount"
                case precipitationProbability = "probability_of_precipitation"
            }
        }

        let properties: Properties?
    }

    /// MET Norway has a step of 1 hour for the first days, and then of 6 hours.
    static func metNorway(_ data: Data) throws -> [ForecastPoint] {
        let clean = NetworkSecurity.stripUTF8BOM(data)
        let response = try JSONDecoder().decode(MetNorwayResponse.self, from: clean)
        var byEpoch: [Int64: ForecastPoint] = [:]
        for step in response.properties?.timeseries?.elements ?? [] {
            guard let timeStr = step.time, let time = parseISO8601(timeStr) else { continue }
            let instant = step.data?.instant?.details
            let next1 = step.data?.next1Hours
            let next6 = step.data?.next6Hours
            let next12 = step.data?.next12Hours
            let nextHour = next1?.details
            let nextHours = nextHour ?? next6?.details
            let symbolCode = next1?.summary?.symbolCode ?? next6?.summary?.symbolCode ?? next12?.summary?.symbolCode
            let temp = validTemperature(instant?.temperature?.value)
            let hum = percentage(instant?.humidity?.value)
            let explicitDewPoint = instant?.dewPoint?.value.flatMap { ($0.isFinite && (-120.0...70.0).contains($0)) ? $0 : nil }
            let dp: Double? = explicitDewPoint ?? {
                guard let temp, let hum else { return nil }
                return Solar.dewPoint(temperature: temp, humidity: hum)
            }()
            let precipHours = nextHour != nil ? 1 : (next6?.details != nil ? 6 : 1)
            let pt = ForecastPoint(
                time: time,
                temperature: temp,
                dewPoint: dp,
                humidity: hum,
                surfacePressure: validPressure(instant?.pressure?.value),
                uvIndex: nonNegative(instant?.uvIndex?.value, max: 30.0),
                windSpeed: nonNegative(instant?.windSpeed?.value, max: 150.0),
                windGusts: nonNegative(instant?.windGusts?.value, max: 150.0),
                windDirection: finite(instant?.windDirection?.value).map { positiveRemainder($0, 360) },
                precipitation: nonNegative(nextHours?.precipitation?.value, max: 1000.0),
                precipitationHours: precipHours,
                precipitationProbability: percentage(nextHours?.precipitationProbability?.value),
                cloudCover: percentage(instant?.cloudCover?.value),
                weatherCode: mapMetNorwaySymbolToWMO(symbolCode)
            )
            let epoch = Int64(time.timeIntervalSince1970.rounded())
            if let existing = byEpoch[epoch] {
                byEpoch[epoch] = mergePoints(existing: existing, incoming: pt)
            } else {
                byEpoch[epoch] = pt
            }
        }
        let sorted = byEpoch.keys.sorted().compactMap { byEpoch[$0] }
        return try withoutEmptyEnd(sorted)
    }

    private static func mergePoints(existing: ForecastPoint, incoming: ForecastPoint) -> ForecastPoint {
        ForecastPoint(
            time: incoming.time,
            temperature: incoming.temperature ?? existing.temperature,
            apparentTemperature: incoming.apparentTemperature ?? existing.apparentTemperature,
            dewPoint: incoming.dewPoint ?? existing.dewPoint,
            humidity: incoming.humidity ?? existing.humidity,
            surfacePressure: incoming.surfacePressure ?? existing.surfacePressure,
            uvIndex: incoming.uvIndex ?? existing.uvIndex,
            windSpeed: incoming.windSpeed ?? existing.windSpeed,
            windGusts: incoming.windGusts ?? existing.windGusts,
            windDirection: incoming.windDirection ?? existing.windDirection,
            precipitation: incoming.precipitation ?? existing.precipitation,
            precipitationHours: incoming.precipitation != nil ? incoming.precipitationHours : existing.precipitationHours,
            precipitationProbability: incoming.precipitationProbability ?? existing.precipitationProbability,
            cloudCover: incoming.cloudCover ?? existing.cloudCover,
            weatherCode: incoming.weatherCode ?? existing.weatherCode,
            precipitationStep: incoming.precipitationStep ?? existing.precipitationStep
        )
    }

    private static func mapMetNorwaySymbolToWMO(_ symbolCode: String?) -> Int? {
        guard let raw = symbolCode?.trimmingCharacters(in: .whitespacesAndNewlines).lowercased(),
              !raw.isEmpty else { return nil }
        let code = raw.split(separator: "_").first.map(String.init) ?? raw
        if code.contains("thunder") { return 95 }
        if code.contains("snow") {
            if code.contains("heavy") { return 75 }
            if code.contains("light") { return 71 }
            return 73
        }
        if code.contains("sleet") { return 68 }
        if code.contains("rainshowers") {
            if code.contains("heavy") { return 82 }
            if code.contains("light") { return 80 }
            return 81
        }
        if code.contains("rain") {
            if code.contains("heavy") { return 65 }
            if code.contains("light") { return 61 }
            return 63
        }
        switch code {
        case "fog": return 45
        case "cloudy": return 3
        case "partlycloudy": return 2
        case "fair": return 1
        case "clearsky": return 0
        default: return nil
        }
    }

    // MARK: - Open-Meteo Air Quality & Pollen

    private struct OpenMeteoAirQualityResponse: Decodable {
        struct Hourly: Decodable {
            let time: [LossyDouble]?
            let europeanAQI: [LossyDouble]?
            let usAQI: [LossyDouble]?
            let pm25: [LossyDouble]?
            let pm10: [LossyDouble]?
            let ozone: [LossyDouble]?
            let alderPollen: [LossyDouble]?
            let birchPollen: [LossyDouble]?
            let grassPollen: [LossyDouble]?
            let mugwortPollen: [LossyDouble]?
            let olivePollen: [LossyDouble]?
            let ragweedPollen: [LossyDouble]?

            enum CodingKeys: String, CodingKey {
                case time
                case europeanAQI = "european_aqi"
                case usAQI = "us_aqi"
                case pm25 = "pm2_5"
                case pm10
                case ozone
                case alderPollen = "alder_pollen"
                case birchPollen = "birch_pollen"
                case grassPollen = "grass_pollen"
                case mugwortPollen = "mugwort_pollen"
                case olivePollen = "olive_pollen"
                case ragweedPollen = "ragweed_pollen"
            }
        }

        let hourly: Hourly?
        let error: Bool?
        let reason: String?
    }

    static func airQuality(_ data: Data, fetchedAt: Date = Date()) throws -> AirQualityForecast {
        let clean = NetworkSecurity.stripUTF8BOM(data)
        let response = try JSONDecoder().decode(OpenMeteoAirQualityResponse.self, from: clean)
        if response.error == true {
            throw ForecastParseError.rejected(NetworkSecurity.redactSecrets(response.reason ?? "Unknown error"))
        }
        guard let hourly = response.hourly, let times = hourly.time, !times.isEmpty else {
            throw ForecastParseError.noForecast
        }

        func value(_ values: [LossyDouble]?, _ index: Int, max upper: Double) -> Double? {
            guard let values, values.indices.contains(index) else { return nil }
            return nonNegative(values[index].value, max: upper)
        }

        func aqiInt(_ values: [LossyDouble]?, _ index: Int) -> Int? {
            guard let raw = value(values, index, max: 1_000) else { return nil }
            return Int(raw.rounded())
        }

        var byEpoch: [Int64: AirQualityPoint] = [:]
        for (index, rawTS) in times.enumerated() {
            guard let ts = rawTS.value, ts.isFinite else { continue }
            let eu = aqiInt(hourly.europeanAQI, index)
            let us = aqiInt(hourly.usAQI, index)
            let pm25 = value(hourly.pm25, index, max: 10_000)
            let pm10 = value(hourly.pm10, index, max: 10_000)
            let ozone = value(hourly.ozone, index, max: 10_000)
            let alder = value(hourly.alderPollen, index, max: 100_000)
            let birch = value(hourly.birchPollen, index, max: 100_000)
            let grass = value(hourly.grassPollen, index, max: 100_000)
            let mugwort = value(hourly.mugwortPollen, index, max: 100_000)
            let olive = value(hourly.olivePollen, index, max: 100_000)
            let ragweed = value(hourly.ragweedPollen, index, max: 100_000)
            let hasAny = eu != nil || us != nil || pm25 != nil || pm10 != nil || ozone != nil
                || alder != nil || birch != nil || grass != nil || mugwort != nil || olive != nil || ragweed != nil
            guard hasAny else { continue }
            let epoch = Int64(ts.rounded())
            let incoming = AirQualityPoint(
                time: Date(timeIntervalSince1970: Double(epoch)),
                europeanAQI: eu,
                usAQI: us,
                pm25: pm25,
                pm10: pm10,
                ozone: ozone,
                alderPollen: alder,
                birchPollen: birch,
                grassPollen: grass,
                mugwortPollen: mugwort,
                olivePollen: olive,
                ragweedPollen: ragweed
            )
            if let existing = byEpoch[epoch] {
                byEpoch[epoch] = AirQualityPoint(
                    time: incoming.time,
                    europeanAQI: incoming.europeanAQI ?? existing.europeanAQI,
                    usAQI: incoming.usAQI ?? existing.usAQI,
                    pm25: incoming.pm25 ?? existing.pm25,
                    pm10: incoming.pm10 ?? existing.pm10,
                    ozone: incoming.ozone ?? existing.ozone,
                    alderPollen: incoming.alderPollen ?? existing.alderPollen,
                    birchPollen: incoming.birchPollen ?? existing.birchPollen,
                    grassPollen: incoming.grassPollen ?? existing.grassPollen,
                    mugwortPollen: incoming.mugwortPollen ?? existing.mugwortPollen,
                    olivePollen: incoming.olivePollen ?? existing.olivePollen,
                    ragweedPollen: incoming.ragweedPollen ?? existing.ragweedPollen
                )
            } else {
                byEpoch[epoch] = incoming
            }
        }
        let points = byEpoch.keys.sorted().compactMap { byEpoch[$0] }
        guard !points.isEmpty else { throw ForecastParseError.noForecast }
        return AirQualityForecast(fetchedAt: fetchedAt, points: points)
    }

    // MARK: - Geocoding

    private struct GeocodingResponse: Decodable {
        struct Place: Decodable {
            let id: LossyInt?
            let name: String?
            let latitude: LossyDouble?
            let longitude: LossyDouble?
            let country: String?
            let countryCode: String?
            let admin1: String?
            let timezone: String?

            enum CodingKeys: String, CodingKey {
                case id, name, latitude, longitude, country, admin1, timezone
                case countryCode = "country_code"
            }
        }

        /// Missing when nothing matches.
        let results: LossyArray<Place>?
        let error: Bool?
        let reason: String?
    }

    static func geocoding(_ data: Data) throws -> [City] {
        let clean = NetworkSecurity.stripUTF8BOM(data)
        let response = try JSONDecoder().decode(GeocodingResponse.self, from: clean)
        if response.error == true {
            throw ForecastParseError.rejected(NetworkSecurity.redactSecrets(response.reason ?? "Unknown error"))
        }
        func cleaned(_ value: String?) -> String? {
            let trimmed = value?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
            return trimmed.isEmpty ? nil : trimmed.precomposedStringWithCanonicalMapping
        }
        return (response.results?.elements ?? []).compactMap { place in
            guard let id = place.id?.value,
                  let name = cleaned(place.name),
                  let rawLat = place.latitude?.value,
                  let rawLon = place.longitude?.value,
                  rawLat.isFinite, rawLon.isFinite,
                  (-90...90).contains(rawLat), (-180...180).contains(rawLon) else {
                return nil
            }
            let lat = rawLat == 0 ? 0.0 : rawLat
            let lon = rawLon == 0 ? 0.0 : rawLon
            let tz = cleaned(place.timezone).flatMap { City.resolveTimeZone(identifier: $0) != nil ? $0 : nil }
            return City(
                id: id,
                name: name,
                region: cleaned(place.admin1),
                country: cleaned(place.country),
                countryCode: cleaned(place.countryCode)?.uppercased(),
                latitude: lat,
                longitude: lon,
                timeZoneID: tz
            )
        }
    }

    /// Some models only cover a few days: the remaining hours are filled with nulls.
    private static func withoutEmptyEnd(_ points: [ForecastPoint]) throws -> [ForecastPoint] {
        var points = points
        while let last = points.last, last.temperature == nil, last.windSpeed == nil {
            points.removeLast()
        }
        if points.isEmpty { throw ForecastParseError.noForecast }
        return points
    }
}
