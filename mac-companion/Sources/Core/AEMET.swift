// SPDX-License-Identifier: LGPL-3.0-only
import Foundation

/// Errors raised while querying or parsing AEMET OpenData responses.
enum AEMETError: Error, Equatable, Sendable {
    case unauthorized
    case rateLimited
    case rejected(String)
    case invalidEnvelope
    case noMunicipality
    case noForecast
}

/// Spain coverage detection, OpenData URL builders, and pure parsers for AEMET hourly municipality forecasts.
enum AEMET {
    /// AEMET OpenData API base URL.
    static let openDataBase = "https://opendata.aemet.es/opendata"
    /// AEMET OpenData master list of Spanish municipalities (fallback when geolocation HTML fails).
    static let maestroMunicipiosURL = URL(string: "\(openDataBase)/api/maestro/municipios")!

    // MARK: - Spain coverage

    /// Whether a city is covered by AEMET (Mainland Spain, Balearic Islands, Canary Islands, Ceuta, Melilla).
    static func isInSpain(city: City) -> Bool {
        if let code = city.countryCode?.trimmingCharacters(in: .whitespacesAndNewlines), !code.isEmpty {
            return code.uppercased() == "ES"
        }
        if let country = city.country?.trimmingCharacters(in: .whitespacesAndNewlines).lowercased(), !country.isEmpty {
            let spainNames: Set<String> = ["spain", "españa", "espana", "espagne", "spanien", "spagna", "espanha"]
            if spainNames.contains(country) { return true }
            let neighborExclusions: Set<String> = [
                "portugal", "france", "andorra", "gibraltar", "morocco", "marruecos", "maroc",
                "united kingdom", "uk", "united states", "usa",
            ]
            if neighborExclusions.contains(country) { return false }
        }
        return isInSpain(latitude: city.latitude, longitude: city.longitude, countryCode: nil)
    }

    /// Pure coordinate & ISO-2 country-code check for Spanish territory.
    ///
    /// - Covers Mainland Spain + Balearic Islands (`35.8...43.9`, `-9.5...4.5`), Ceuta/Melilla
    ///   (`35.1...36.0`, `-5.6...-2.8`), Canary Islands (`27.5...29.5`, `-18.3...-13.3`), or `countryCode == "ES"`.
    /// - When a non-empty `countryCode` other than `"ES"` is provided, returns `false`.
    /// - When `countryCode` is nil, excludes mainland Portugal's Atlantic strip (`36.9...41.8`, `-9.55...-7.45`)
    ///   so Lisbon/Porto/Faro don't false-positive inside the Iberian bounding box.
    static func isInSpain(latitude: Double, longitude: Double, countryCode: String? = nil) -> Bool {
        if let code = countryCode?.trimmingCharacters(in: .whitespacesAndNewlines), !code.isEmpty {
            return code.uppercased() == "ES"
        }
        guard latitude.isFinite, longitude.isFinite else { return false }
        if isInCanaryIslands(latitude: latitude, longitude: longitude) { return true }
        // Ceuta and Melilla
        if (35.1...36.0).contains(latitude) && (-5.6...(-2.8)).contains(longitude) { return true }
        // Mainland Spain + Balearic Islands
        if (35.8...43.9).contains(latitude) && (-9.5...4.5).contains(longitude) {
            // Exclude mainland Portugal (Lisbon, Porto, Coimbra, Faro) while keeping Galicia (lat > 41.8)
            // and Extremadura / western Andalusia (lon > -7.45).
            if (36.9...41.8).contains(latitude) && (-9.55...(-7.45)).contains(longitude) {
                return false
            }
            return true
        }
        return false
    }

    static func isInCanaryIslands(latitude: Double, longitude: Double) -> Bool {
        (27.5...29.5).contains(latitude) && (-18.3...(-13.3)).contains(longitude)
    }

    /// Official Spanish civil time zone (`Atlantic/Canary` for Canary Islands, `Europe/Madrid` elsewhere).
    static func timeZone(forLatitude latitude: Double, longitude: Double, cityTimeZoneID: String? = nil) -> TimeZone {
        if let id = cityTimeZoneID, id == "Atlantic/Canary" || id == "Europe/Madrid",
           let tz = TimeZone(identifier: id) {
            return tz
        }
        if isInCanaryIslands(latitude: latitude, longitude: longitude),
           let canary = TimeZone(identifier: "Atlantic/Canary") {
            return canary
        }
        return TimeZone(identifier: "Europe/Madrid") ?? .gmt
    }

    // MARK: - URLs

    static func geolocationURL(latitude: Double, longitude: Double) -> URL {
        var components = URLComponents(string: "https://www.aemet.es/es/eltiempo/prediccion/municipios/geolocalizacion")!
        let locale = Locale(identifier: "en_US_POSIX")
        components.queryItems = [
            URLQueryItem(name: "munhome", value: "no_mun"),
            URLQueryItem(name: "y", value: String(format: "%.4f", locale: locale, ForecastAPI.truncated(latitude))),
            URLQueryItem(name: "x", value: String(format: "%.4f", locale: locale, ForecastAPI.truncated(longitude))),
        ]
        return components.url!
    }

    static func hourlyEnvelopeURL(municipalityID: String) -> URL {
        URL(string: "\(openDataBase)/api/prediccion/especifica/municipio/horaria/\(municipalityID)")!
    }

    // MARK: - Encoding helper

    /// AEMET OpenData often sends ISO-8859-15 / Latin-1 JSON containing accented Spanish names.
    /// Converts non-UTF-8 payloads to UTF-8 so `JSONDecoder` never fails on Spanish accents.
    static func utf8Data(from data: Data) -> Data {
        if String(data: data, encoding: .utf8) != nil { return data }
        if let latin1 = String(data: data, encoding: .isoLatin1) {
            return Data(latin1.utf8)
        }
        return data
    }

    // MARK: - Geolocation & Maestro Municipality Parsers

    /// Extracts the 5-digit INE municipality code from AEMET's geolocation HTML page (`id(\d{5})`).
    static func parseMunicipalityID(fromGeolocationHTML html: String) -> String? {
        let patterns = [
            #"/es/eltiempo/prediccion/municipios/[^'"\s<>]+-id(\d{5})"#,
            #"id(\d{5})"#,
        ]
        let nsRange = NSRange(html.startIndex..<html.endIndex, in: html)
        for pattern in patterns {
            guard let regex = try? NSRegularExpression(pattern: pattern, options: []),
                  let match = regex.firstMatch(in: html, options: [], range: nsRange),
                  match.numberOfRanges >= 2,
                  let range = Range(match.range(at: 1), in: html)
            else { continue }
            return String(html[range])
        }
        return nil
    }

    static func parseMunicipalityID(fromGeolocationData data: Data) -> String? {
        guard let html = String(data: data, encoding: .utf8) ?? String(data: data, encoding: .isoLatin1) else {
            return nil
        }
        return parseMunicipalityID(fromGeolocationHTML: html)
    }

    private struct MaestroMunicipio: Decodable {
        let id: String?
        let latitudDec: FlexibleDouble?
        let longitudDec: FlexibleDouble?

        enum CodingKeys: String, CodingKey {
            case id
            case latitudDec = "latitud_dec"
            case longitudDec = "longitud_dec"
        }
    }

    private struct FlexibleDouble: Decodable {
        let value: Double

        init(from decoder: Decoder) throws {
            let container = try decoder.singleValueContainer()
            if let num = try? container.decode(Double.self) {
                value = num
            } else if let str = try? container.decode(String.self),
                      let num = Double(str.replacingOccurrences(of: ",", with: ".").trimmingCharacters(in: .whitespaces)) {
                value = num
            } else {
                throw DecodingError.typeMismatch(
                    Double.self,
                    DecodingError.Context(codingPath: decoder.codingPath, debugDescription: "Expected Double or numeric String")
                )
            }
        }
    }

    /// Fallback nearest-municipality lookup from AEMET `/api/maestro/municipios` JSON.
    static func nearestMunicipalityID(
        latitude: Double,
        longitude: Double,
        fromMaestroJSON data: Data,
        maxDistanceKm: Double = 50.0
    ) -> String? {
        let normalized = utf8Data(from: data)
        guard let municipios = try? JSONDecoder().decode([MaestroMunicipio].self, from: normalized) else {
            return nil
        }
        var bestID: String?
        var bestDistanceKm = maxDistanceKm
        for item in municipios {
            guard let rawID = item.id,
                  let lat = item.latitudDec?.value,
                  let lon = item.longitudDec?.value else { continue }
            let code = normalizeMunicipalityID(rawID)
            guard code.count == 5 else { continue }
            let dist = haversineKm(lat1: latitude, lon1: longitude, lat2: lat, lon2: lon)
            if dist <= bestDistanceKm {
                bestDistanceKm = dist
                bestID = code
            }
        }
        return bestID
    }

    private static func normalizeMunicipalityID(_ raw: String) -> String {
        let trimmed = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        let stripped = trimmed.lowercased().hasPrefix("id") ? String(trimmed.dropFirst(2)) : trimmed
        guard stripped.count == 5, stripped.allSatisfy({ $0.isASCII && $0.isNumber }) else { return "" }
        return stripped
    }

    private static func haversineKm(lat1: Double, lon1: Double, lat2: Double, lon2: Double) -> Double {
        let r = 6371.0
        let dLat = (lat2 - lat1) * .pi / 180.0
        let dLon = (lon2 - lon1) * .pi / 180.0
        let a = sin(dLat / 2) * sin(dLat / 2)
            + cos(lat1 * .pi / 180.0) * cos(lat2 * .pi / 180.0) * sin(dLon / 2) * sin(dLon / 2)
        return 2 * r * atan2(sqrt(a), sqrt(max(0, 1 - a)))
    }

    // MARK: - OpenData Envelope Parser

    private struct Envelope: Decodable {
        let estado: Int?
        let descripcion: String?
        let datos: String?
    }

    /// Parses the AEMET OpenData first-step envelope `{ "estado": 200, "datos": "https://..." }`.
    static func parseEnvelope(_ data: Data) throws -> URL {
        let normalized = utf8Data(from: data)
        guard let envelope = try? JSONDecoder().decode(Envelope.self, from: normalized) else {
            throw AEMETError.invalidEnvelope
        }
        if let estado = envelope.estado, estado != 200 {
            switch estado {
            case 401, 403: throw AEMETError.unauthorized
            case 429: throw AEMETError.rateLimited
            default: throw AEMETError.rejected(envelope.descripcion ?? "HTTP \(estado)")
            }
        }
        guard let rawURL = envelope.datos?.trimmingCharacters(in: .whitespacesAndNewlines),
              !rawURL.isEmpty,
              let url = URL(string: rawURL),
              url.scheme?.lowercased() == "https" else {
            throw AEMETError.invalidEnvelope
        }
        return url
    }

    // MARK: - Hourly Forecast JSON Parser

    private struct HourlyResult: Decodable {
        let prediccion: HourlyPrediction?
    }

    private struct HourlyPrediction: Decodable {
        let dia: [HourlyDay]?
    }

    private struct HourlyDay: Decodable {
        let fecha: String
        let estadoCielo: [ForecastEntry]?
        let precipitacion: [ForecastEntry]?
        let probPrecipitacion: [ForecastEntry]?
        let temperatura: [ForecastEntry]?
        let sensTermica: [ForecastEntry]?
        let humedadRelativa: [ForecastEntry]?
        let vientoAndRachaMax: [ForecastEntry]?
    }

    private struct ForecastEntry: Decodable {
        let periodo: String?
        let value: String?
        let direccion: [String]?
        let velocidad: [String]?

        enum CodingKeys: String, CodingKey {
            case periodo, value, direccion, velocidad
        }

        init(from decoder: Decoder) throws {
            let container = try decoder.container(keyedBy: CodingKeys.self)
            periodo = try? container.decodeIfPresent(String.self, forKey: .periodo)
            if let str = try? container.decodeIfPresent(String.self, forKey: .value) {
                value = str
            } else if let num = try? container.decodeIfPresent(Double.self, forKey: .value) {
                value = String(num)
            } else {
                value = nil
            }
            direccion = try? container.decodeIfPresent([String].self, forKey: .direccion)
            velocidad = try? container.decodeIfPresent([String].self, forKey: .velocidad)
        }
    }

    /// Parses AEMET OpenData hourly municipality JSON (`prediccion.dia[]`) into `ForecastPoint`s.
    static func parseHourlyForecast(_ data: Data, timeZone: TimeZone) throws -> [ForecastPoint] {
        let normalized = utf8Data(from: data)
        let results = try JSONDecoder().decode([HourlyResult].self, from: normalized)

        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = timeZone

        struct HourBucket {
            var temperature: Double?
            var apparentTemperature: Double?
            var humidity: Double?
            var precipitation: Double?
            var precipitationProbability: Double?
            var windSpeed: Double?
            var windGusts: Double?
            var windDirection: Double?
            var cloudCover: Double?
            var weatherCode: Int?
        }

        var buckets: [Date: HourBucket] = [:]

        func dateFor(dayString: String, hour: Int) -> Date? {
            let datePart = String(dayString.prefix(10))
            let parts = datePart.split(separator: "-")
            guard parts.count == 3,
                  let year = Int(parts[0]),
                  let month = Int(parts[1]),
                  let day = Int(parts[2]) else { return nil }
            var comps = DateComponents()
            comps.calendar = calendar
            comps.timeZone = timeZone
            comps.year = year
            comps.month = month
            comps.day = day
            comps.hour = hour
            comps.minute = 0
            comps.second = 0
            return calendar.date(from: comps)
        }

        func hourFromPeriodo(_ periodo: String?) -> Int? {
            guard let periodo, periodo.count >= 2, let hour = Int(periodo.prefix(2)) else { return nil }
            return hour
        }

        func hoursFromRangePeriodo(_ periodo: String?) -> [Int] {
            guard let periodo else { return [] }
            let trimmed = periodo.trimmingCharacters(in: .whitespacesAndNewlines)
            if trimmed.count == 4,
               let start = Int(trimmed.prefix(2)),
               let end = Int(trimmed.suffix(2)),
               start < end, start >= 0, end <= 24 {
                return Array(start..<end)
            }
            if let hour = hourFromPeriodo(trimmed) {
                return [hour]
            }
            return []
        }

        for result in results {
            for day in result.prediccion?.dia ?? [] {
                for entry in day.temperatura ?? [] {
                    guard let h = hourFromPeriodo(entry.periodo),
                          let date = dateFor(dayString: day.fecha, hour: h),
                          let val = parseDouble(entry.value) else { continue }
                    buckets[date, default: HourBucket()].temperature = val
                }
                for entry in day.sensTermica ?? [] {
                    guard let h = hourFromPeriodo(entry.periodo),
                          let date = dateFor(dayString: day.fecha, hour: h),
                          let val = parseDouble(entry.value) else { continue }
                    buckets[date, default: HourBucket()].apparentTemperature = val
                }
                for entry in day.humedadRelativa ?? [] {
                    guard let h = hourFromPeriodo(entry.periodo),
                          let date = dateFor(dayString: day.fecha, hour: h),
                          let val = parseDouble(entry.value) else { continue }
                    buckets[date, default: HourBucket()].humidity = val
                }
                for entry in day.precipitacion ?? [] {
                    guard let h = hourFromPeriodo(entry.periodo),
                          let date = dateFor(dayString: day.fecha, hour: h),
                          let val = parsePrecipitation(entry.value) else { continue }
                    buckets[date, default: HourBucket()].precipitation = val
                }
                for entry in day.vientoAndRachaMax ?? [] {
                    guard let h = hourFromPeriodo(entry.periodo),
                          let date = dateFor(dayString: day.fecha, hour: h) else { continue }
                    var bucket = buckets[date, default: HourBucket()]
                    if let dirCode = entry.direccion?.first, let degrees = windDirectionDegrees(dirCode) {
                        bucket.windDirection = degrees
                    }
                    if let speedStr = entry.velocidad?.first, let speedKmh = parseDouble(speedStr) {
                        bucket.windSpeed = speedKmh / 3.6
                    }
                    if let gustKmh = parseDouble(entry.value) {
                        bucket.windGusts = gustKmh / 3.6
                    }
                    buckets[date] = bucket
                }
                for entry in day.estadoCielo ?? [] {
                    guard let h = hourFromPeriodo(entry.periodo),
                          let date = dateFor(dayString: day.fecha, hour: h),
                          let code = entry.value,
                          let sky = skyState(code) else { continue }
                    var bucket = buckets[date, default: HourBucket()]
                    bucket.cloudCover = sky.cloudCover
                    bucket.weatherCode = sky.weatherCode
                    buckets[date] = bucket
                }
                for entry in day.probPrecipitacion ?? [] {
                    guard let prob = parseDouble(entry.value) else { continue }
                    for h in hoursFromRangePeriodo(entry.periodo) {
                        guard let date = dateFor(dayString: day.fecha, hour: h) else { continue }
                        if buckets[date] != nil {
                            buckets[date]?.precipitationProbability = prob
                        }
                    }
                }
            }
        }

        let sortedDates = buckets.keys.sorted()
        var points: [ForecastPoint] = sortedDates.compactMap { date in
            guard let b = buckets[date] else { return nil }
            let dewPoint: Double?
            if let t = b.temperature, let rh = b.humidity {
                dewPoint = Solar.dewPoint(temperature: t, humidity: rh)
            } else {
                dewPoint = nil
            }
            return ForecastPoint(
                time: date,
                temperature: b.temperature,
                apparentTemperature: b.apparentTemperature,
                dewPoint: dewPoint,
                humidity: b.humidity,
                windSpeed: b.windSpeed,
                windGusts: b.windGusts,
                windDirection: b.windDirection,
                precipitation: b.precipitation,
                precipitationHours: 1,
                precipitationProbability: b.precipitationProbability,
                cloudCover: b.cloudCover,
                weatherCode: b.weatherCode
            )
        }

        while let last = points.last, last.temperature == nil, last.windSpeed == nil {
            points.removeLast()
        }
        guard !points.isEmpty else { throw AEMETError.noForecast }
        return points
    }

    // MARK: - Field conversions

    /// Parses AEMET precipitation strings, treating `"Ip"` (inapreciable / trace) as `0.0`.
    static func parsePrecipitation(_ raw: String?) -> Double? {
        guard let trimmed = raw?.trimmingCharacters(in: .whitespacesAndNewlines), !trimmed.isEmpty else {
            return nil
        }
        if trimmed.caseInsensitiveCompare("Ip") == .orderedSame {
            return 0.0
        }
        return parseDouble(trimmed)
    }

    private static func parseDouble(_ raw: String?) -> Double? {
        guard let trimmed = raw?.trimmingCharacters(in: .whitespacesAndNewlines), !trimmed.isEmpty else {
            return nil
        }
        return Double(trimmed.replacingOccurrences(of: ",", with: "."))
    }

    /// Converts Spanish (`N`, `NE`, `E`, `SE`, `S`, `SO`, `O`, `NO`) and English compass directions to degrees.
    /// Returns `nil` for calm (`"C"`) or unknown strings.
    static func windDirectionDegrees(_ code: String) -> Double? {
        switch code.trimmingCharacters(in: .whitespacesAndNewlines).uppercased() {
        case "N": return 0
        case "NNE": return 22.5
        case "NE": return 45
        case "ENE": return 67.5
        case "E": return 90
        case "ESE": return 112.5
        case "SE": return 135
        case "SSE": return 157.5
        case "S": return 180
        case "SSO", "SSW": return 202.5
        case "SO", "SW": return 225
        case "OSO", "WSW": return 247.5
        case "O", "W": return 270
        case "ONO", "WNW": return 292.5
        case "NO", "NW": return 315
        case "NNO", "NNW": return 337.5
        default: return nil
        }
    }

    /// Maps AEMET `estadoCielo` codes (e.g., `"11"`, `"13n"`, `"25"`, `"51n"`) to cloud cover % and WMO weather code.
    static func skyState(_ rawCode: String) -> (cloudCover: Double, weatherCode: Int)? {
        var code = rawCode.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        if code.hasSuffix("n") { code.removeLast() }
        guard !code.isEmpty else { return nil }

        switch code {
        case "11": return (0, 0)     // Despejado
        case "12": return (20, 1)    // Poco nuboso
        case "13": return (50, 2)    // Intervalos nubosos
        case "14": return (75, 3)    // Nuboso
        case "15": return (90, 3)    // Muy nuboso
        case "16": return (100, 3)   // Cubierto
        case "17": return (30, 1)    // Nubes altas
        case "43": return (65, 61)   // Intervalos nubosos con lluvia escasa
        case "44": return (80, 61)   // Nuboso con lluvia escasa
        case "45": return (90, 61)   // Muy nuboso con lluvia escasa
        case "46": return (100, 61)  // Cubierto con lluvia escasa
        case "23": return (70, 63)   // Intervalos nubosos con lluvia
        case "24": return (85, 63)   // Nuboso con lluvia
        case "25": return (95, 63)   // Muy nuboso con lluvia
        case "26": return (100, 63)  // Cubierto con lluvia
        case "71": return (65, 71)   // Intervalos nubosos con nieve escasa
        case "72": return (80, 71)   // Nuboso con nieve escasa
        case "73": return (90, 71)   // Muy nuboso con nieve escasa
        case "74": return (100, 71)  // Cubierto con nieve escasa
        case "33": return (75, 73)   // Intervalos nubosos con nieve
        case "34": return (85, 73)   // Nuboso con nieve
        case "35": return (95, 73)   // Muy nuboso con nieve
        case "36": return (100, 73)  // Cubierto con nieve
        case "51", "52", "53", "54": return (90, 95) // Tormenta
        case "61", "62", "63", "64": return (90, 95) // Tormenta con lluvia escasa
        case "81": return (90, 45)   // Niebla
        case "82": return (70, 45)   // Bruma
        case "83": return (50, 45)   // Calima
        default:
            if code.hasPrefix("4") { return (80, 61) }
            if code.hasPrefix("2") { return (90, 63) }
            if code.hasPrefix("7") { return (85, 71) }
            if code.hasPrefix("3") { return (90, 73) }
            if code.hasPrefix("5") || code.hasPrefix("6") { return (90, 95) }
            if code.hasPrefix("8") { return (80, 45) }
            return nil
        }
    }
}

// MARK: - Municipality disk cache

/// Disk-backed cache mapping truncated coordinates to AEMET 5-digit INE municipality codes (30-day TTL).
actor AEMETMunicipalityCache {
    static let timeToLive: TimeInterval = 30 * 24 * 3600
    static let fileName = "aemet_municipalities.json"

    static var defaultFile: URL? {
        FileManager.default.urls(for: .cachesDirectory, in: .userDomainMask).first?
            .appendingPathComponent(Bundle.main.bundleIdentifier ?? "io.github.brunoalumn.skysplit.mac")
            .appendingPathComponent(fileName)
    }

    private struct Entry: Codable, Equatable {
        let id: String
        let cachedAt: Date
    }

    private let file: URL?
    private var loaded = false
    private var entries: [String: Entry] = [:]

    /// - Parameter file: nil keeps everything in memory (for tests and snapshots).
    init(file: URL? = AEMETMunicipalityCache.defaultFile) {
        self.file = file
    }

    static func key(latitude: Double, longitude: Double) -> String {
        String(
            format: "%.4f_%.4f",
            locale: Locale(identifier: "en_US_POSIX"),
            ForecastAPI.truncated(latitude),
            ForecastAPI.truncated(longitude)
        )
    }

    func municipalityID(forLatitude latitude: Double, longitude: Double, now: Date = Date()) -> String? {
        loadIfNeeded()
        let k = Self.key(latitude: latitude, longitude: longitude)
        guard let entry = entries[k] else { return nil }
        let age = now.timeIntervalSince(entry.cachedAt)
        guard age >= 0 && age < Self.timeToLive else {
            entries[k] = nil
            persist()
            return nil
        }
        return entry.id
    }

    func store(municipalityID: String, forLatitude latitude: Double, longitude: Double, now: Date = Date()) {
        loadIfNeeded()
        entries = entries.filter { _, entry in
            let age = now.timeIntervalSince(entry.cachedAt)
            return age >= 0 && age < Self.timeToLive
        }
        entries[Self.key(latitude: latitude, longitude: longitude)] = Entry(id: municipalityID, cachedAt: now)
        persist()
    }

    private func loadIfNeeded() {
        guard !loaded else { return }
        loaded = true
        guard let file, let data = try? Data(contentsOf: file),
              let decoded = try? JSONDecoder().decode([String: Entry].self, from: data) else { return }
        entries = decoded
    }

    private func persist() {
        guard let file else { return }
        let directory = file.deletingLastPathComponent()
        try? FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        let encoder = JSONEncoder()
        encoder.outputFormatting = [.sortedKeys]
        guard let data = try? encoder.encode(entries) else { return }
        try? data.write(to: file, options: .atomic)
    }
}
