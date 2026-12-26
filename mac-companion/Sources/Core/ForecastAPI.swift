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
        if let comma = primary.firstIndex(of: ",") {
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
        let tokens = qualifier
            .split(whereSeparator: { $0 == "," || $0.isWhitespace })
            .map { City.normalizedText(String($0)) }
            .filter { !$0.isEmpty }
        guard !tokens.isEmpty else { return cities }

        let matched = cities.filter { city in
            let haystack = City.normalizedText(
                [city.region, city.country, city.countryCode].compactMap { $0 }.joined(separator: " ")
            )
            guard !haystack.isEmpty else { return false }
            return tokens.allSatisfy { token in
                if token.count == 2, let code = city.countryCode?.lowercased(), code == token {
                    return true
                }
                return haystack.contains(token)
            }
        }
        return matched.isEmpty ? cities : matched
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
            let time: [Double]
            let temperature: [Double?]?
            let apparentTemperature: [Double?]?
            let dewPoint: [Double?]?
            let precipitation: [Double?]?
            let precipitationProbability: [Double?]?
            let cloudCover: [Double?]?
            let humidity: [Double?]?
            let windSpeed: [Double?]?
            let windDirection: [Double?]?
            let windGusts: [Double?]?
            let pressureMsl: [Double?]?
            let surfacePressure: [Double?]?
            let uvIndex: [Double?]?
            let weatherCode: [Int?]?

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

    private static func finite(_ value: Double?) -> Double? {
        guard let value, value.isFinite else { return nil }
        return value
    }

    private static func nonNegative(_ value: Double?) -> Double? {
        guard let value, value.isFinite else { return nil }
        return max(value, 0)
    }

    private static func percentage(_ value: Double?) -> Double? {
        guard let value, value.isFinite else { return nil }
        return min(max(value, 0), 100)
    }

    /// Open-Meteo gives the precipitation of the preceding hour, whereas we want it for the hour that starts.
    ///
    /// - Parameter stepHours: step of the model. Open-Meteo always turns it into an hourly forecast.
    static func openMeteo(_ data: Data, stepHours: Int = 1) throws -> [ForecastPoint] {
        let response = try JSONDecoder().decode(OpenMeteoResponse.self, from: data)
        if response.error == true {
            throw ForecastParseError.rejected(NetworkSecurity.redactSecrets(response.reason ?? "Unknown error"))
        }
        guard let hourly = response.hourly else { throw ForecastParseError.noForecast }

        func value(_ values: [Double?]?, _ index: Int) -> Double? {
            guard let values, values.indices.contains(index) else { return nil }
            return finite(values[index])
        }

        func intValue(_ values: [Int?]?, _ index: Int) -> Int? {
            guard let values, values.indices.contains(index) else { return nil }
            return values[index]
        }

        let points: [ForecastPoint] = hourly.time.enumerated().compactMap { index, time in
            guard time.isFinite else { return nil }
            let temp = value(hourly.temperature, index)
            let hum = percentage(value(hourly.humidity, index))
            let dp = value(hourly.dewPoint, index) ?? {
                if let temp, let hum { return Solar.dewPoint(temperature: temp, humidity: hum) }
                return nil
            }()
            return ForecastPoint(
                time: Date(timeIntervalSince1970: time),
                temperature: temp,
                apparentTemperature: value(hourly.apparentTemperature, index),
                dewPoint: dp,
                humidity: hum,
                surfacePressure: value(hourly.pressureMsl, index) ?? value(hourly.surfacePressure, index),
                uvIndex: nonNegative(value(hourly.uvIndex, index)),
                windSpeed: nonNegative(value(hourly.windSpeed, index)),
                windGusts: nonNegative(value(hourly.windGusts, index)),
                windDirection: value(hourly.windDirection, index).map { positiveRemainder($0, 360) },
                precipitation: nonNegative(value(hourly.precipitation, index + 1)),
                precipitationProbability: percentage(value(hourly.precipitationProbability, index + 1)),
                cloudCover: percentage(value(hourly.cloudCover, index)),
                weatherCode: intValue(hourly.weatherCode, index)
            )
        }
        return try withoutEmptyEnd(points.sorted { $0.time < $1.time }.withPrecipitationSteps(stepHours: stepHours))
    }

    /// What the weather was, hour by hour. The rain of an hour is the one of the next entry, so the last one has none.
    static func observations(_ data: Data) throws -> [HourlyObservation] {
        let response = try JSONDecoder().decode(OpenMeteoResponse.self, from: data)
        if response.error == true {
            throw ForecastParseError.rejected(NetworkSecurity.redactSecrets(response.reason ?? "Unknown error"))
        }
        guard let hourly = response.hourly else { throw ForecastParseError.noForecast }

        func value(_ values: [Double?]?, _ index: Int) -> Double? {
            guard let values, values.indices.contains(index) else { return nil }
            return finite(values[index])
        }
        return hourly.time.enumerated().compactMap { index, time in
            guard time.isFinite else { return nil }
            let observation = HourlyObservation(
                time: Date(timeIntervalSince1970: time),
                temperature: value(hourly.temperature, index),
                windSpeed: nonNegative(value(hourly.windSpeed, index)),
                precipitation: nonNegative(value(hourly.precipitation, index + 1))
            )
            let isEmpty = observation.temperature == nil && observation.windSpeed == nil
                && observation.precipitation == nil
            return isEmpty ? nil : observation
        }
    }

    // MARK: - MET Norway

    private struct MetNorwayResponse: Decodable {
        struct Properties: Decodable {
            let timeseries: [Step]?
        }

        struct Step: Decodable {
            let time: String
            let data: StepData?
        }

        struct StepData: Decodable {
            let instant: Period?
            let next1Hours: Period?
            let next6Hours: Period?

            enum CodingKeys: String, CodingKey {
                case instant
                case next1Hours = "next_1_hours"
                case next6Hours = "next_6_hours"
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
            let temperature: Double?
            let pressure: Double?
            let humidity: Double?
            let cloudCover: Double?
            let windSpeed: Double?
            let windGusts: Double?
            let windDirection: Double?
            let precipitation: Double?
            let precipitationProbability: Double?

            enum CodingKeys: String, CodingKey {
                case temperature = "air_temperature"
                case pressure = "air_pressure_at_sea_level"
                case humidity = "relative_humidity"
                case cloudCover = "cloud_area_fraction"
                case windSpeed = "wind_speed"
                case windGusts = "wind_speed_of_gust"
                case windDirection = "wind_from_direction"
                case precipitation = "precipitation_amount"
                case precipitationProbability = "probability_of_precipitation"
            }
        }

        let properties: Properties?
    }

    /// MET Norway has a step of 1 hour for the first days, and then of 6 hours.
    static func metNorway(_ data: Data) throws -> [ForecastPoint] {
        let response = try JSONDecoder().decode(MetNorwayResponse.self, from: data)
        let points: [ForecastPoint] = (response.properties?.timeseries ?? []).compactMap { step in
            guard let time = parseISO8601(step.time) else { return nil }
            let instant = step.data?.instant?.details
            let next1 = step.data?.next1Hours
            let next6 = step.data?.next6Hours
            let nextHour = next1?.details
            let nextHours = nextHour ?? next6?.details
            let symbolCode = next1?.summary?.symbolCode ?? next6?.summary?.symbolCode
            let temp = finite(instant?.temperature)
            let hum = percentage(instant?.humidity)
            let dp: Double? = if let temp, let hum {
                Solar.dewPoint(temperature: temp, humidity: hum)
            } else {
                nil
            }
            return ForecastPoint(
                time: time,
                temperature: temp,
                dewPoint: dp,
                humidity: hum,
                surfacePressure: finite(instant?.pressure),
                windSpeed: nonNegative(instant?.windSpeed),
                windGusts: nonNegative(instant?.windGusts),
                windDirection: finite(instant?.windDirection).map { positiveRemainder($0, 360) },
                precipitation: nonNegative(nextHours?.precipitation),
                precipitationHours: nextHour != nil ? 1 : 6,
                precipitationProbability: percentage(nextHours?.precipitationProbability),
                cloudCover: percentage(instant?.cloudCover),
                weatherCode: mapMetNorwaySymbolToWMO(symbolCode)
            )
        }
        return try withoutEmptyEnd(points.sorted { $0.time < $1.time })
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
            let time: [Double]
            let europeanAQI: [Double?]?
            let usAQI: [Double?]?
            let pm25: [Double?]?
            let pm10: [Double?]?
            let ozone: [Double?]?
            let alderPollen: [Double?]?
            let birchPollen: [Double?]?
            let grassPollen: [Double?]?
            let mugwortPollen: [Double?]?
            let olivePollen: [Double?]?
            let ragweedPollen: [Double?]?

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
        let response = try JSONDecoder().decode(OpenMeteoAirQualityResponse.self, from: data)
        if response.error == true {
            throw ForecastParseError.rejected(NetworkSecurity.redactSecrets(response.reason ?? "Unknown error"))
        }
        guard let hourly = response.hourly, !hourly.time.isEmpty else { throw ForecastParseError.noForecast }

        func value(_ values: [Double?]?, _ index: Int) -> Double? {
            guard let values, values.indices.contains(index) else { return nil }
            return nonNegative(values[index])
        }

        func aqiInt(_ values: [Double?]?, _ index: Int) -> Int? {
            guard let raw = value(values, index) else { return nil }
            return Int(min(raw, 1_000).rounded())
        }

        let points: [AirQualityPoint] = hourly.time.enumerated().compactMap { index, ts in
            guard ts.isFinite else { return nil }
            let eu = aqiInt(hourly.europeanAQI, index)
            let us = aqiInt(hourly.usAQI, index)
            let pm25 = value(hourly.pm25, index)
            let pm10 = value(hourly.pm10, index)
            let ozone = value(hourly.ozone, index)
            if eu == nil && us == nil && pm25 == nil && ozone == nil { return nil }
            return AirQualityPoint(
                time: Date(timeIntervalSince1970: ts),
                europeanAQI: eu,
                usAQI: us,
                pm25: pm25,
                pm10: pm10,
                ozone: ozone,
                alderPollen: value(hourly.alderPollen, index),
                birchPollen: value(hourly.birchPollen, index),
                grassPollen: value(hourly.grassPollen, index),
                mugwortPollen: value(hourly.mugwortPollen, index),
                olivePollen: value(hourly.olivePollen, index),
                ragweedPollen: value(hourly.ragweedPollen, index)
            )
        }
        .sorted { $0.time < $1.time }
        guard !points.isEmpty else { throw ForecastParseError.noForecast }
        return AirQualityForecast(fetchedAt: fetchedAt, points: points)
    }

    // MARK: - Geocoding

    private struct GeocodingResponse: Decodable {
        struct Place: Decodable {
            let id: Int
            let name: String
            let latitude: Double
            let longitude: Double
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
        let results: [Place]?
        let error: Bool?
        let reason: String?
    }

    static func geocoding(_ data: Data) throws -> [City] {
        let response = try JSONDecoder().decode(GeocodingResponse.self, from: data)
        if response.error == true {
            throw ForecastParseError.rejected(NetworkSecurity.redactSecrets(response.reason ?? "Unknown error"))
        }
        func cleaned(_ value: String?) -> String? {
            let trimmed = value?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
            return trimmed.isEmpty ? nil : trimmed.precomposedStringWithCanonicalMapping
        }
        return (response.results ?? []).compactMap { place in
            guard let name = cleaned(place.name) else { return nil }
            guard place.latitude.isFinite, place.longitude.isFinite,
                  (-90...90).contains(place.latitude), (-180...180).contains(place.longitude) else {
                return nil
            }
            let lat = place.latitude == 0 ? 0.0 : place.latitude
            let lon = place.longitude == 0 ? 0.0 : place.longitude
            let tz = cleaned(place.timezone).flatMap { TimeZone(identifier: $0) != nil ? $0 : nil }
            return City(
                id: place.id,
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
