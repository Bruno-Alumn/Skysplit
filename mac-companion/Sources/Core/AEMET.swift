// SPDX-License-Identifier: LGPL-3.0-only
import Foundation

/// Errors raised while querying or parsing AEMET OpenData responses.
enum AEMETError: Error, Equatable, Sendable {
    case unauthorized
    case rateLimited(retryAfter: TimeInterval?)
    case rejected(String)
    case invalidEnvelope
    case noMunicipality
    case noForecast
}

/// Spain coverage detection, OpenData URL builders, and pure parsers for AEMET hourly municipality forecasts.
enum AEMET {
    /// AEMET OpenData API base URL.
    static let openDataBase = "https://opendata.aemet.es/opendata"
    /// Allowed host for AEMET OpenData `datos` redirect URLs.
    static let allowedOpenDataHost = "opendata.aemet.es"
    /// AEMET OpenData master list of Spanish municipalities (fallback when geolocation HTML fails).
    static let maestroMunicipiosURL = URL(string: "\(openDataBase)/api/maestro/municipios")!

    // MARK: - Spain coverage

    /// Whether a city is covered by AEMET (Mainland Spain, Balearic Islands, Canary Islands, Ceuta, Melilla).
    static func isInSpain(city: City) -> Bool {
        if let code = city.countryCode?.trimmingCharacters(in: .whitespacesAndNewlines), !code.isEmpty {
            return code.uppercased() == "ES"
        }
        if let country = city.country?.trimmingCharacters(in: .whitespacesAndNewlines).lowercased(), !country.isEmpty {
            let spainNames: Set<String> = [
                "spain", "españa", "espana", "espagne", "spanien", "spagna", "espanha", "spanje", "hiszpania",
            ]
            if spainNames.contains(country) { return true }
            let neighborExclusions: Set<String> = [
                "portugal", "france", "francia", "frankreich", "andorra", "andorre", "gibraltar",
                "morocco", "marruecos", "maroc", "marokko", "algeria", "argelia", "algérie", "algerie",
                "united kingdom", "reino unido", "uk", "united states", "usa", "italy", "italia",
                "tunisia", "túnez", "mauritania", "western sahara",
            ]
            if neighborExclusions.contains(country) { return false }
        }
        return isInSpain(latitude: city.latitude, longitude: city.longitude, countryCode: nil)
    }

    /// Pure coordinate & ISO-2 country-code check for Spanish territory.
    ///
    /// - When a non-empty `countryCode` is provided, strictly checks `countryCode == "ES"`.
    /// - Otherwise verifies Canary Islands, Ceuta, Melilla, Balearic Islands, or Mainland Spain
    ///   while accurately excluding Portugal border towns, Andorra, Gibraltar, the French Pyrenees / SW France,
    ///   northern Morocco, and coastal Algeria.
    static func isInSpain(latitude: Double, longitude: Double, countryCode: String? = nil) -> Bool {
        if let code = countryCode?.trimmingCharacters(in: .whitespacesAndNewlines), !code.isEmpty {
            return code.uppercased() == "ES"
        }
        guard latitude.isFinite, longitude.isFinite else { return false }
        if isInCanaryIslands(latitude: latitude, longitude: longitude) { return true }
        if isInCeutaOrMelilla(latitude: latitude, longitude: longitude) { return true }
        if isInBalearicIslands(latitude: latitude, longitude: longitude) { return true }
        return isInMainlandSpain(latitude: latitude, longitude: longitude)
    }

    static func isInCanaryIslands(latitude: Double, longitude: Double) -> Bool {
        (27.60...29.46).contains(latitude) && (-18.22...(-13.30)).contains(longitude)
    }

    private static func isInCeutaOrMelilla(latitude: Double, longitude: Double) -> Bool {
        let inCeuta = (35.86...35.93).contains(latitude) && (-5.39...(-5.27)).contains(longitude)
        let inMelilla = (35.26...35.33).contains(latitude) && (-2.98...(-2.91)).contains(longitude)
        return inCeuta || inMelilla
    }

    private static func isInBalearicIslands(latitude: Double, longitude: Double) -> Bool {
        (38.60...40.15).contains(latitude) && (1.15...4.38).contains(longitude)
    }

    private static func isInMainlandSpain(latitude: Double, longitude: Double) -> Bool {
        guard (35.95...43.85).contains(latitude), (-9.35...3.40).contains(longitude) else { return false }

        // Exclude Gibraltar (keeps La Línea, Algeciras, and Tarifa in Spain).
        if (36.105...36.156).contains(latitude) && (-5.368...(-5.334)).contains(longitude) {
            return false
        }
        // Exclude Andorra (keeps La Seu d'Urgell and Puigcerdà in Spain).
        if (42.425...42.660).contains(latitude) && (1.405...1.790).contains(longitude) {
            return false
        }
        // Exclude southern France / French Pyrenees north of the Spain–France border.
        if longitude > -1.80 {
            let maxLat = piecewiseLinear(
                x: longitude,
                segments: [
                    (-1.80, 43.38),
                    (-0.75, 43.08),
                    (0.00, 42.75),
                    (0.80, 42.85),
                    (1.45, 42.65),
                    (1.85, 42.46),
                    (3.40, 42.45),
                ]
            )
            if latitude > maxLat { return false }
        }
        // Exclude open Mediterranean / northern Algeria south of the Levante coast (Balearics matched above).
        if longitude > -1.80 {
            let minLat = piecewiseLinear(
                x: longitude,
                segments: [
                    (-1.80, 36.60),
                    (0.20, 38.55),
                    (3.40, 40.50),
                ]
            )
            if latitude < minLat { return false }
        }
        // Exclude mainland Portugal along the western Guadiana/Alentejo/Beira/Douro border and northern Minho/Trás-os-Montes border.
        if longitude < -6.20 {
            if latitude < 37.20 {
                if longitude < -7.412 { return false }
            } else if latitude < 41.88 {
                let minLon = piecewiseLinear(
                    x: latitude,
                    segments: [
                        (37.20, -7.412),
                        (37.25, -7.410),
                        (38.00, -7.05),
                        (38.88, -7.08),
                        (39.30, -7.32),
                        (39.75, -7.00),
                        (40.55, -6.85),
                        (41.05, -6.80),
                        (41.50, -6.22),
                        (41.88, -6.68),
                    ]
                )
                if longitude < minLon { return false }
            } else if latitude < 42.15 && longitude < -6.55 {
                let minGaliciaLat = piecewiseLinear(
                    x: longitude,
                    segments: [
                        (-8.90, 41.89),
                        (-8.64, 42.035),
                        (-8.18, 42.10),
                        (-8.15, 41.85),
                        (-7.45, 41.84),
                        (-6.55, 41.96),
                    ]
                )
                if latitude < minGaliciaLat { return false }
            }
        }
        return true
    }

    private static func piecewiseLinear(x: Double, segments: [(Double, Double)]) -> Double {
        guard let first = segments.first, let last = segments.last else { return 0 }
        if x <= first.0 { return first.1 }
        if x >= last.0 { return last.1 }
        for idx in 1..<segments.count {
            let lo = segments[idx - 1]
            let hi = segments[idx]
            if x <= hi.0 {
                let span = hi.0 - lo.0
                guard span > 0 else { return hi.1 }
                let t = (x - lo.0) / span
                return lo.1 + (hi.1 - lo.1) * t
            }
        }
        return last.1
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

    /// Strict HTTPS + host + no-userinfo check for AEMET OpenData `datos` redirect URLs (prevents API-key exfiltration).
    static func isAllowedDatosURL(_ url: URL) -> Bool {
        NetworkSecurity.isAllowedURL(url, policy: .openDataAEMET)
    }

    /// Parses an HTTP `Retry-After` header (delta-seconds or RFC 7231 HTTP-date) clamped to `15s...600s`.
    static func parseRetryAfter(_ header: String?, now: Date = Date()) -> TimeInterval? {
        HTTPResilience.parseRetryAfter(header, now: now, minSeconds: 15, maxSeconds: 600)
    }

    /// True iff `id` is strictly a 5-digit ASCII INE municipality code (e.g. `"28079"`).
    static func isValidMunicipalityID(_ id: String) -> Bool {
        id.count == 5 && id.allSatisfy { $0.isASCII && $0.isNumber }
    }

    // MARK: - Encoding helper

    /// AEMET OpenData often sends ISO-8859-15 / Latin-1 JSON containing accented Spanish names,
    /// and occasionally includes a UTF-8 BOM. Normalizes to clean UTF-8 for `JSONDecoder`.
    static func utf8Data(from data: Data) -> Data {
        let bytes = NetworkSecurity.stripUTF8BOM(data)
        if String(data: bytes, encoding: .utf8) != nil { return bytes }
        if let latin1 = String(data: bytes, encoding: .isoLatin1) {
            return Data(latin1.utf8)
        }
        return bytes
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
            let code = String(html[range])
            if isValidMunicipalityID(code) { return code }
        }
        return nil
    }

    static func parseMunicipalityID(fromGeolocationData data: Data) -> String? {
        guard let html = String(data: utf8Data(from: data), encoding: .utf8) else {
            return nil
        }
        return parseMunicipalityID(fromGeolocationHTML: html)
    }

    struct MaestroMunicipality: Codable, Equatable, Sendable {
        let id: String
        let latitude: Double
        let longitude: Double
    }

    private struct MaestroMunicipio: Decodable {
        let id: String?
        let latitudDec: LossyDouble?
        let longitudDec: LossyDouble?

        enum CodingKeys: String, CodingKey {
            case id
            case latitudDec = "latitud_dec"
            case longitudDec = "longitud_dec"
        }
    }

    /// Parses AEMET `/api/maestro/municipios` JSON into compact validated municipality coordinates.
    static func parseMaestroMunicipios(_ data: Data) -> [MaestroMunicipality] {
        let normalized = utf8Data(from: data)
        guard let decoded = try? JSONDecoder().decode(LossyArray<MaestroMunicipio>.self, from: normalized) else {
            return []
        }
        let municipios = decoded.elements
        var parsed: [MaestroMunicipality] = []
        parsed.reserveCapacity(municipios.count)
        for item in municipios {
            guard let rawID = item.id,
                  let lat = item.latitudDec?.value,
                  let lon = item.longitudDec?.value,
                  lat.isFinite, lon.isFinite,
                  (-90.0...90.0).contains(lat),
                  (-180.0...180.0).contains(lon) else { continue }
            let code = normalizeMunicipalityID(rawID)
            guard isValidMunicipalityID(code) else { continue }
            parsed.append(MaestroMunicipality(id: code, latitude: lat, longitude: lon))
        }
        return parsed
    }

    /// Fallback nearest-municipality lookup from pre-parsed maestro entries.
    static func nearestMunicipalityID(
        latitude: Double,
        longitude: Double,
        in municipalities: [MaestroMunicipality],
        maxDistanceKm: Double = 50.0
    ) -> String? {
        var bestID: String?
        var bestDistanceKm = maxDistanceKm
        for item in municipalities {
            let dist = haversineKm(lat1: latitude, lon1: longitude, lat2: item.latitude, lon2: item.longitude)
            if dist <= bestDistanceKm {
                bestDistanceKm = dist
                bestID = item.id
            }
        }
        return bestID
    }

    /// Fallback nearest-municipality lookup from AEMET `/api/maestro/municipios` JSON.
    static func nearestMunicipalityID(
        latitude: Double,
        longitude: Double,
        fromMaestroJSON data: Data,
        maxDistanceKm: Double = 50.0
    ) -> String? {
        nearestMunicipalityID(
            latitude: latitude,
            longitude: longitude,
            in: parseMaestroMunicipios(data),
            maxDistanceKm: maxDistanceKm
        )
    }

    private static func normalizeMunicipalityID(_ raw: String) -> String {
        let trimmed = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        let stripped = trimmed.lowercased().hasPrefix("id") ? String(trimmed.dropFirst(2)) : trimmed
        guard isValidMunicipalityID(stripped) else { return "" }
        return stripped
    }

    private static func haversineKm(lat1: Double, lon1: Double, lat2: Double, lon2: Double) -> Double {
        let r = 6371.0088
        let dLat = (lat2 - lat1) * .pi / 180.0
        let dLon = (lon2 - lon1) * .pi / 180.0
        let a = sin(dLat / 2) * sin(dLat / 2)
            + cos(lat1 * .pi / 180.0) * cos(lat2 * .pi / 180.0) * sin(dLon / 2) * sin(dLon / 2)
        return 2 * r * atan2(sqrt(max(0, min(1, a))), sqrt(max(0, 1 - min(1, a))))
    }

    // MARK: - OpenData Envelope Parser

    private struct Envelope: Decodable {
        let estado: LossyInt?
        let descripcion: String?
        let datos: String?
    }

    /// Checks whether a `datos`-step JSON object is actually an AEMET error envelope (`estado != 200`, e.g. 429/401).
    static func checkErrorEnvelope(_ data: Data) -> AEMETError? {
        let normalized = utf8Data(from: data)
        guard let first = normalized.first(where: { $0 != 0x20 && $0 != 0x09 && $0 != 0x0A && $0 != 0x0D }),
              first == UInt8(ascii: "{"),
              let envelope = try? JSONDecoder().decode(Envelope.self, from: normalized),
              let estado = envelope.estado?.value,
              estado != 200 else {
            return nil
        }
        switch estado {
        case 401, 403: return .unauthorized
        case 429: return .rateLimited(retryAfter: nil)
        default:
            let sanitized = NetworkSecurity.redactSecrets(envelope.descripcion ?? "HTTP \(estado)")
            return .rejected(sanitized)
        }
    }

    /// Parses the AEMET OpenData first-step envelope `{ "estado": 200, "datos": "https://opendata.aemet.es/..." }`.
    static func parseEnvelope(_ data: Data) throws -> URL {
        let normalized = utf8Data(from: data)
        guard let envelope = try? JSONDecoder().decode(Envelope.self, from: normalized) else {
            throw AEMETError.invalidEnvelope
        }
        if let estado = envelope.estado?.value, estado != 200 {
            switch estado {
            case 401, 403: throw AEMETError.unauthorized
            case 429: throw AEMETError.rateLimited(retryAfter: nil)
            default:
                let sanitized = NetworkSecurity.redactSecrets(envelope.descripcion ?? "HTTP \(estado)")
                throw AEMETError.rejected(sanitized)
            }
        }
        guard let rawURL = envelope.datos?.trimmingCharacters(in: .whitespacesAndNewlines),
              !rawURL.isEmpty,
              let url = URL(string: rawURL),
              isAllowedDatosURL(url) else {
            throw AEMETError.invalidEnvelope
        }
        return url
    }

    // MARK: - Hourly Forecast JSON Parser

    private struct HourlyResult: Decodable {
        let prediccion: HourlyPrediction?
    }

    private struct HourlyPrediction: Decodable {
        let dia: LossyArray<HourlyDay>?
    }

    private struct HourlyDay: Decodable {
        let fecha: String?
        let estadoCielo: LossyArray<ForecastEntry>?
        let precipitacion: LossyArray<ForecastEntry>?
        let nieve: LossyArray<ForecastEntry>?
        let probPrecipitacion: LossyArray<ForecastEntry>?
        let temperatura: LossyArray<ForecastEntry>?
        let sensTermica: LossyArray<ForecastEntry>?
        let humedadRelativa: LossyArray<ForecastEntry>?
        let vientoAndRachaMax: LossyArray<ForecastEntry>?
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
            } else if let num = try? container.decodeIfPresent(Double.self, forKey: .value), num.isFinite {
                value = String(num)
            } else {
                value = nil
            }
            if let dirs = try? container.decodeIfPresent(LossyArray<String>.self, forKey: .direccion) {
                direccion = dirs.elements
            } else if let single = try? container.decodeIfPresent(String.self, forKey: .direccion) {
                direccion = [single]
            } else {
                direccion = nil
            }
            if let spds = try? container.decodeIfPresent(LossyArray<LossyDouble>.self, forKey: .velocidad) {
                velocidad = spds.elements.compactMap { $0.value.map { String($0) } }
            } else if let single = try? container.decodeIfPresent(String.self, forKey: .velocidad) {
                velocidad = [single]
            } else if let singleNum = try? container.decodeIfPresent(Double.self, forKey: .velocidad), singleNum.isFinite {
                velocidad = [String(singleNum)]
            } else {
                velocidad = nil
            }
        }
    }

    /// Resolves all valid UTC instants for a local civil date (`year-month-day`) and hour offset (`0...30`)
    /// in `timeZone`, handling EU spring-forward gaps and fall-back repeated hours monotonically:
    /// - Spring-forward nonexistent hour (e.g. `02:00` in `Europe/Madrid` or `01:00` in `Atlantic/Canary`) returns `[]`.
    /// - Normal local hour returns `[date]`.
    /// - Fall-back repeated hour returns `[dstDate, standardDate]` in strictly increasing UTC order.
    static func resolveLocalHourDates(
        year: Int,
        month: Int,
        day: Int,
        hourOffset: Int,
        in timeZone: TimeZone
    ) -> [Date] {
        guard (1...12).contains(month), (1...31).contains(day), (0...30).contains(hourOffset) else {
            return []
        }
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = timeZone

        let extraDays = hourOffset / 24
        let targetHour = hourOffset % 24

        // Anchor at local midnight of the requested civil date (never a DST transition hour in Spain),
        // then advance by `extraDays` to find the target civil day.
        var midnightComps = DateComponents()
        midnightComps.calendar = calendar
        midnightComps.timeZone = timeZone
        midnightComps.year = year
        midnightComps.month = month
        midnightComps.day = day
        midnightComps.hour = 0
        midnightComps.minute = 0
        midnightComps.second = 0
        guard let baseMidnight = calendar.date(from: midnightComps) else { return [] }
        let targetMidnight: Date
        if extraDays > 0 {
            guard let shifted = calendar.date(byAdding: .day, value: extraDays, to: baseMidnight) else { return [] }
            targetMidnight = shifted
        } else {
            targetMidnight = baseMidnight
        }
        let targetDayComps = calendar.dateComponents([.year, .month, .day], from: targetMidnight)
        guard let tYear = targetDayComps.year,
              let tMonth = targetDayComps.month,
              let tDay = targetDayComps.day else { return [] }

        // Probe UTC hours across the civil day (up to 25 hours for fall-back days) and collect exact wall-clock matches.
        var matches: [Date] = []
        for step in 0...25 {
            let candidate = targetMidnight.addingTimeInterval(Double(step) * 3600)
            let c = calendar.dateComponents([.year, .month, .day, .hour], from: candidate)
            if c.year == tYear && c.month == tMonth && c.day == tDay && c.hour == targetHour {
                matches.append(candidate)
            }
        }
        return matches
    }

    /// Parses AEMET OpenData hourly municipality JSON (`prediccion.dia[]`) into strictly monotonic UTC `ForecastPoint`s.
    static func parseHourlyForecast(_ data: Data, timeZone: TimeZone) throws -> [ForecastPoint] {
        let normalized = utf8Data(from: data)
        if let envelopeError = checkErrorEnvelope(normalized) {
            throw envelopeError
        }
        let results = try JSONDecoder().decode(LossyArray<HourlyResult>.self, from: normalized).elements

        struct DayKey: Hashable {
            let year: Int
            let month: Int
            let day: Int
        }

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
        var probPrecipByDate: [Date: Double] = [:]
        var hourCache: [String: [Date]] = [:]

        func parseDayKey(_ dayString: String) -> DayKey? {
            let datePart = String(dayString.prefix(10))
            let parts = datePart.split(separator: "-")
            guard parts.count == 3,
                  let year = Int(parts[0]),
                  let month = Int(parts[1]),
                  let day = Int(parts[2]) else { return nil }
            return DayKey(year: year, month: month, day: day)
        }

        func datesFor(dayKey: DayKey, hourOffset: Int) -> [Date] {
            let key = "\(dayKey.year)-\(dayKey.month)-\(dayKey.day)#\(hourOffset)"
            if let cached = hourCache[key] { return cached }
            let resolved = resolveLocalHourDates(
                year: dayKey.year,
                month: dayKey.month,
                day: dayKey.day,
                hourOffset: hourOffset,
                in: timeZone
            )
            hourCache[key] = resolved
            return resolved
        }

        func nextDate(dayKey: DayKey, hourOffset: Int, seenCounts: inout [Int: Int]) -> Date? {
            let matches = datesFor(dayKey: dayKey, hourOffset: hourOffset)
            guard !matches.isEmpty else { return nil }
            let occurrence = seenCounts[hourOffset, default: 0]
            seenCounts[hourOffset] = occurrence + 1
            return matches[min(occurrence, matches.count - 1)]
        }

        func hourFromPeriodo(_ periodo: String?) -> Int? {
            guard let periodo else { return nil }
            let trimmed = periodo.trimmingCharacters(in: .whitespacesAndNewlines)
            guard trimmed.count >= 2, let hour = Int(trimmed.prefix(2)), (0...24).contains(hour) else { return nil }
            return hour
        }

        func hoursFromRangePeriodo(_ periodo: String?) -> [Int] {
            guard let periodo else { return [] }
            let clean = periodo.trimmingCharacters(in: .whitespacesAndNewlines).replacingOccurrences(of: "-", with: "")
            if clean.count == 2, let hour = Int(clean), (0...24).contains(hour) {
                return [hour]
            }
            if clean.count == 4,
               let start = Int(clean.prefix(2)),
               let rawEnd = Int(clean.suffix(2)),
               (0...23).contains(start), (0...24).contains(rawEnd) {
                let end = rawEnd <= start ? rawEnd + 24 : rawEnd
                return Array(start..<end)
            }
            return []
        }

        for result in results {
            for day in result.prediccion?.dia?.elements ?? [] {
                guard let fecha = day.fecha, let dayKey = parseDayKey(fecha) else { continue }

                var tempSeen: [Int: Int] = [:]
                for entry in day.temperatura?.elements ?? [] {
                    guard let h = hourFromPeriodo(entry.periodo),
                          let date = nextDate(dayKey: dayKey, hourOffset: h, seenCounts: &tempSeen),
                          let val = parseTemperature(entry.value) else { continue }
                    buckets[date, default: HourBucket()].temperature = val
                }

                var feelsSeen: [Int: Int] = [:]
                for entry in day.sensTermica?.elements ?? [] {
                    guard let h = hourFromPeriodo(entry.periodo),
                          let date = nextDate(dayKey: dayKey, hourOffset: h, seenCounts: &feelsSeen),
                          let val = parseTemperature(entry.value) else { continue }
                    buckets[date, default: HourBucket()].apparentTemperature = val
                }

                var humiditySeen: [Int: Int] = [:]
                for entry in day.humedadRelativa?.elements ?? [] {
                    guard let h = hourFromPeriodo(entry.periodo),
                          let date = nextDate(dayKey: dayKey, hourOffset: h, seenCounts: &humiditySeen),
                          let val = parsePercentage(entry.value) else { continue }
                    buckets[date, default: HourBucket()].humidity = val
                }

                var precipSeen: [Int: Int] = [:]
                for entry in day.precipitacion?.elements ?? [] {
                    guard let h = hourFromPeriodo(entry.periodo),
                          let date = nextDate(dayKey: dayKey, hourOffset: h, seenCounts: &precipSeen),
                          let val = parsePrecipitation(entry.value) else { continue }
                    buckets[date, default: HourBucket()].precipitation = val
                }

                var snowSeen: [Int: Int] = [:]
                for entry in day.nieve?.elements ?? [] {
                    guard let h = hourFromPeriodo(entry.periodo),
                          let date = nextDate(dayKey: dayKey, hourOffset: h, seenCounts: &snowSeen),
                          let val = parsePrecipitation(entry.value) else { continue }
                    let existing = buckets[date]?.precipitation
                    buckets[date, default: HourBucket()].precipitation = existing.map { max($0, val) } ?? val
                }

                var windSeen: [Int: Int] = [:]
                var gustSeen: [Int: Int] = [:]
                for entry in day.vientoAndRachaMax?.elements ?? [] {
                    guard let h = hourFromPeriodo(entry.periodo) else { continue }
                    let hasWind = entry.direccion != nil || entry.velocidad != nil
                    let parsedGust = parseNonNegative(entry.value)

                    if hasWind {
                        guard let date = nextDate(dayKey: dayKey, hourOffset: h, seenCounts: &windSeen) else { continue }
                        var bucket = buckets[date, default: HourBucket()]
                        if let dirCode = entry.direccion?.first, let degrees = windDirectionDegrees(dirCode) {
                            bucket.windDirection = degrees
                        }
                        if let speedStr = entry.velocidad?.first, let speedKmh = parseNonNegative(speedStr, max: 540.0) {
                            bucket.windSpeed = speedKmh / 3.6
                        }
                        if let gustKmh = parsedGust, gustKmh <= 540.0 {
                            bucket.windGusts = gustKmh / 3.6
                            gustSeen[h] = max(gustSeen[h, default: 0], windSeen[h, default: 0])
                        }
                        buckets[date] = bucket
                    } else if let gustKmh = parsedGust, gustKmh <= 540.0 {
                        guard let date = nextDate(dayKey: dayKey, hourOffset: h, seenCounts: &gustSeen) else { continue }
                        buckets[date, default: HourBucket()].windGusts = gustKmh / 3.6
                    }
                }

                var skySeen: [Int: Int] = [:]
                for entry in day.estadoCielo?.elements ?? [] {
                    guard let h = hourFromPeriodo(entry.periodo),
                          let date = nextDate(dayKey: dayKey, hourOffset: h, seenCounts: &skySeen),
                          let code = entry.value,
                          let sky = skyState(code) else { continue }
                    var bucket = buckets[date, default: HourBucket()]
                    bucket.cloudCover = sky.cloudCover
                    bucket.weatherCode = sky.weatherCode
                    buckets[date] = bucket
                }

                for entry in day.probPrecipitacion?.elements ?? [] {
                    guard let prob = parsePercentage(entry.value) else { continue }
                    for h in hoursFromRangePeriodo(entry.periodo) {
                        for date in datesFor(dayKey: dayKey, hourOffset: h) {
                            probPrecipByDate[date] = prob
                        }
                    }
                }
            }
        }

        for (date, prob) in probPrecipByDate where buckets[date] != nil {
            buckets[date]?.precipitationProbability = prob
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

    private static let negativeZeroTolerance = 1e-6

    /// Parses AEMET precipitation strings, treating `"Ip"` (inapreciable / trace) as `0.0` and rejecting `< -1e-6` or `> 1000 mm` as `nil`.
    static func parsePrecipitation(_ raw: String?) -> Double? {
        guard let trimmed = raw?.trimmingCharacters(in: .whitespacesAndNewlines), !trimmed.isEmpty else {
            return nil
        }
        if trimmed.caseInsensitiveCompare("Ip") == .orderedSame {
            return 0.0
        }
        return parseNonNegative(trimmed, max: 1000.0)
    }

    private static func parseTemperature(_ raw: String?) -> Double? {
        guard let val = parseDouble(raw), (-100.0...70.0).contains(val) else { return nil }
        return val
    }

    private static func parseNonNegative(_ raw: String?, max upper: Double? = nil) -> Double? {
        guard let val = parseDouble(raw), val >= -negativeZeroTolerance else { return nil }
        if let upper, val > upper { return nil }
        return max(val, 0)
    }

    private static func parsePercentage(_ raw: String?) -> Double? {
        guard let val = parseDouble(raw), val >= -negativeZeroTolerance else { return nil }
        return min(max(val, 0), 100)
    }

    private static func parseDouble(_ raw: String?) -> Double? {
        guard let trimmed = raw?.trimmingCharacters(in: .whitespacesAndNewlines), !trimmed.isEmpty else {
            return nil
        }
        guard let value = Double(trimmed.replacingOccurrences(of: ",", with: ".")), value.isFinite else {
            return nil
        }
        return value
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

    /// Canonical AEMET `estadoCielo` table (100% parity with Android `AemetParsers.mapEstadoCielo`).
    /// Maps codes (e.g., `"11"`, `"13n"`, `"25"`, `"27"`, `"43"`, `"51n"`) to cloud cover % and WMO weather code.
    static func skyState(_ rawCode: String) -> (cloudCover: Double, weatherCode: Int)? {
        var code = rawCode.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        if code.hasSuffix("n") { code.removeLast() }
        guard !code.isEmpty else { return nil }

        switch code {
        case "11": return (0, 0)      // Despejado
        case "12": return (25, 1)     // Poco nuboso
        case "13": return (50, 2)     // Intervalos nubosos
        case "14": return (75, 3)     // Nuboso
        case "15": return (90, 3)     // Muy nuboso
        case "16": return (100, 3)    // Cubierto
        case "17": return (35, 2)     // Nubes altas
        case "43": return (55, 51)    // Intervalos nubosos con lluvia escasa
        case "44": return (75, 51)    // Nuboso con lluvia escasa
        case "45": return (90, 53)    // Muy nuboso con lluvia escasa
        case "46": return (100, 53)   // Cubierto con lluvia escasa
        case "23": return (60, 61)    // Intervalos nubosos con lluvia
        case "24": return (80, 61)    // Nuboso con lluvia
        case "25": return (92, 63)    // Muy nuboso con lluvia
        case "26": return (100, 63)   // Cubierto con lluvia
        case "27": return (80, 80)    // Chubascos
        case "71": return (60, 71)    // Intervalos nubosos con nieve escasa
        case "72": return (80, 71)    // Nuboso con nieve escasa
        case "73": return (92, 71)    // Muy nuboso con nieve escasa
        case "74": return (100, 71)   // Cubierto con nieve escasa
        case "33": return (60, 73)    // Intervalos nubosos con nieve
        case "34": return (80, 73)    // Nuboso con nieve
        case "35": return (92, 75)    // Muy nuboso con nieve
        case "36": return (100, 75)   // Cubierto con nieve
        case "51", "61": return (70, 95)   // Tormenta
        case "52", "62": return (85, 95)
        case "53", "63": return (95, 95)
        case "54", "64": return (100, 95)
        case "81": return (90, 45)    // Niebla
        case "82": return (60, 45)    // Bruma
        case "83": return (30, 45)    // Calima
        default:
            if code.hasPrefix("2") { return (80, 61) }
            if code.hasPrefix("3") { return (85, 73) }
            if code.hasPrefix("4") { return (75, 51) }
            if code.hasPrefix("5") || code.hasPrefix("6") { return (85, 95) }
            if code.hasPrefix("7") { return (80, 71) }
            if code.hasPrefix("8") { return (60, 45) }
            return nil
        }
    }
}

// MARK: - Municipality disk cache & resilience state

/// Disk-backed cache mapping truncated coordinates to AEMET 5-digit INE municipality codes (30-day TTL),
/// with corrupted-file recovery, negative-lookup throttling, maestro list caching, and HTTP 429 cooldown backoff.
actor AEMETMunicipalityCache {
    static let timeToLive: TimeInterval = 30 * 24 * 3600
    static let negativeLookupTTL: TimeInterval = 30 * 60
    static let maxEntries = 256
    static let maxNegativeEntries = 128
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
    private var negativeLookups: [String: Date] = [:]
    private var maestroList: (items: [AEMET.MaestroMunicipality], cachedAt: Date)?
    private var rateLimitUntil: Date?
    private var consecutiveRateLimits = 0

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
        loadIfNeeded(now: now)
        let k = Self.key(latitude: latitude, longitude: longitude)
        guard let entry = entries[k] else { return nil }
        let age = now.timeIntervalSince(entry.cachedAt)
        guard AEMET.isValidMunicipalityID(entry.id), age >= 0 && age < Self.timeToLive else {
            entries[k] = nil
            persist()
            return nil
        }
        return entry.id
    }

    func store(municipalityID: String, forLatitude latitude: Double, longitude: Double, now: Date = Date()) {
        guard AEMET.isValidMunicipalityID(municipalityID) else { return }
        loadIfNeeded(now: now)
        entries = entries.filter { _, entry in
            let age = now.timeIntervalSince(entry.cachedAt)
            return AEMET.isValidMunicipalityID(entry.id) && age >= 0 && age < Self.timeToLive
        }
        let k = Self.key(latitude: latitude, longitude: longitude)
        entries[k] = Entry(id: municipalityID, cachedAt: now)
        while entries.count > Self.maxEntries,
              let oldestKey = entries.min(by: { $0.value.cachedAt < $1.value.cachedAt })?.key {
            entries.removeValue(forKey: oldestKey)
        }
        negativeLookups[k] = nil
        persist()
    }

    /// True when a recent lookup for these coordinates found no AEMET municipality and cooldown is still active.
    func isNegativelyCached(forLatitude latitude: Double, longitude: Double, now: Date = Date()) -> Bool {
        let k = Self.key(latitude: latitude, longitude: longitude)
        guard let recordedAt = negativeLookups[k] else { return false }
        let age = now.timeIntervalSince(recordedAt)
        if age >= 0 && age < Self.negativeLookupTTL {
            return true
        }
        negativeLookups[k] = nil
        return false
    }

    func recordNegativeLookup(forLatitude latitude: Double, longitude: Double, now: Date = Date()) {
        negativeLookups = negativeLookups.filter { _, ts in
            let age = now.timeIntervalSince(ts)
            return age >= 0 && age < Self.negativeLookupTTL
        }
        negativeLookups[Self.key(latitude: latitude, longitude: longitude)] = now
        while negativeLookups.count > Self.maxNegativeEntries,
              let oldestKey = negativeLookups.min(by: { $0.value < $1.value })?.key {
            negativeLookups.removeValue(forKey: oldestKey)
        }
    }

    func cachedMaestroList(now: Date = Date()) -> [AEMET.MaestroMunicipality]? {
        guard let maestroList else { return nil }
        let age = now.timeIntervalSince(maestroList.cachedAt)
        guard age >= 0 && age < Self.timeToLive else {
            self.maestroList = nil
            return nil
        }
        return maestroList.items
    }

    func storeMaestroList(_ items: [AEMET.MaestroMunicipality], now: Date = Date()) {
        guard !items.isEmpty else { return }
        maestroList = (items, now)
    }

    private static let maxRateLimitCooldown: TimeInterval = 600.0

    /// True while AEMET HTTP 429 cooldown backoff is active.
    func isRateLimited(now: Date = Date()) -> Bool {
        guard let until = rateLimitUntil else { return false }
        let remaining = until.timeIntervalSince(now)
        if remaining > 0 && remaining <= Self.maxRateLimitCooldown { return true }
        rateLimitUntil = nil
        return false
    }

    /// Records an HTTP 429 rate-limit response using `Retry-After` if present, otherwise exponential backoff (60s -> 120s -> 240s -> 600s max).
    func recordRateLimit(retryAfter: TimeInterval?, now: Date = Date()) {
        consecutiveRateLimits = min(consecutiveRateLimits + 1, 6)
        let backoff = retryAfter ?? min(60.0 * pow(2.0, Double(consecutiveRateLimits - 1)), Self.maxRateLimitCooldown)
        let nextUntil = now.addingTimeInterval(min(max(backoff, 15.0), Self.maxRateLimitCooldown))
        if let existing = rateLimitUntil {
            let existingRemaining = existing.timeIntervalSince(now)
            if existingRemaining <= Self.maxRateLimitCooldown && existing > nextUntil {
                return
            }
        }
        rateLimitUntil = nextUntil
    }

    /// Resets 429 exponential backoff after a successful OpenData response.
    func recordSuccess() {
        consecutiveRateLimits = 0
        rateLimitUntil = nil
    }

    private func loadIfNeeded(now: Date) {
        guard !loaded else { return }
        loaded = true
        guard let file, FileManager.default.fileExists(atPath: file.path) else { return }
        guard let data = try? Data(contentsOf: file),
              let decoded = try? JSONDecoder().decode([String: Entry].self, from: data) else {
            // Recover automatically from corrupted or truncated cache files.
            try? FileManager.default.removeItem(at: file)
            entries = [:]
            return
        }
        let valid = decoded.filter { _, entry in
            let age = now.timeIntervalSince(entry.cachedAt)
            return AEMET.isValidMunicipalityID(entry.id) && age >= 0 && age < Self.timeToLive
        }
        entries = valid
        if valid.count != decoded.count {
            persist()
        }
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
