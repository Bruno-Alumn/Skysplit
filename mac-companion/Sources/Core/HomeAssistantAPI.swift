// SPDX-License-Identifier: LGPL-3.0-only
import Foundation

// MARK: - Home Assistant Local / Tailnet HTTP JSON API (Port 47836)

/// Pure-Swift, UI-framework-free (zero AppKit/Cocoa) Home Assistant read-only HTTP JSON API contract.
/// Shared by macOS (`SkysplitBar`) and iOS/iPadOS (`Skysplit`), byte-for-byte wire-compatible with
/// Skysplit for Android and `home-assistant/custom_components/skysplit`.
enum HomeAssistantAPI {
    /// For builds without an `Info.plist`. Apps have their own version.
    static let fallbackVersion = "2.16.15"
    static let defaultPort: UInt16 = 47836
    static let schemaVersion = 1
    static let serviceName = "skysplit"
    static let maxRequestBytes = 8 * 1024
    static let maxHourlyPoints = 48
    static let maxDailyPoints = 7

    static var platformName: String {
        #if os(iOS)
        return "ios"
        #else
        return "macos"
        #endif
    }

    // MARK: - Security: Client IP Allowlist

    /// Strictly allows ONLY loopback (`127.0.0.0/8`, `::1`), Tailscale (`100.64.0.0/10`, `fd7a:115c:a1e0::/48`),
    /// and private LAN (`10.0.0.0/8`, `172.16.0.0/12`, `192.168.0.0/16`, `fc00::/7`, `fe80::/10`).
    /// Unwraps `[...]`, `%scope`, and IPv4-mapped IPv6 (`::ffff:a.b.c.d`). Rejects public IPs and hostnames.
    static func isAllowedClientIP(_ rawHost: String?) -> Bool {
        guard let rawHost else { return false }
        var host = rawHost.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !host.isEmpty else { return false }
        guard !host.unicodeScalars.contains(where: {
            CharacterSet.whitespacesAndNewlines.contains($0) || CharacterSet.controlCharacters.contains($0)
        }) else { return false }
        if host.hasPrefix("["), let close = host.firstIndex(of: "]") {
            let after = host[host.index(after: close)...]
            guard after.isEmpty || after.hasPrefix("%") else { return false }
            host = String(host[host.index(after: host.startIndex)..<close])
        }
        if let scope = host.firstIndex(of: "%") {
            host = String(host[..<scope])
        }
        guard !host.isEmpty else { return false }

        if let v4 = TailscaleNetwork.ipv4Bytes(host), v4.count == 4 {
            return isAllowedIPv4(v4)
        }
        if let v6 = TailscaleNetwork.ipv6Bytes(host), v6.count == 16 {
            let isMappedV4 = v6[0..<10].allSatisfy { $0 == 0 } && v6[10] == 0xFF && v6[11] == 0xFF
            if isMappedV4 {
                return isAllowedIPv4([v6[12], v6[13], v6[14], v6[15]])
            }
            // ::1 loopback
            if v6[0..<15].allSatisfy({ $0 == 0 }) && v6[15] == 1 {
                return true
            }
            // Tailscale IPv6: fd7a:115c:a1e0::/48
            if v6[0] == 0xFD && v6[1] == 0x7A && v6[2] == 0x11
                && v6[3] == 0x5C && v6[4] == 0xA1 && v6[5] == 0xE0 {
                return true
            }
            // Unique Local IPv6 (RFC 4193): fc00::/7
            if (v6[0] & 0xFE) == 0xFC {
                return true
            }
            // Link-local IPv6: fe80::/10
            if v6[0] == 0xFE && (v6[1] & 0xC0) == 0x80 {
                return true
            }
            return false
        }
        return false
    }

    private static func isAllowedIPv4(_ b: [UInt8]) -> Bool {
        // 127.0.0.0/8 loopback
        if b[0] == 127 { return true }
        // 100.64.0.0/10 Tailscale CGNAT
        if b[0] == 100 && (b[1] & 0b1100_0000) == 0b0100_0000 { return true }
        // 10.0.0.0/8 RFC1918
        if b[0] == 10 { return true }
        // 172.16.0.0/12 RFC1918
        if b[0] == 172 && (16...31).contains(b[1]) { return true }
        // 192.168.0.0/16 RFC1918
        if b[0] == 192 && b[1] == 168 { return true }
        return false
    }

    // MARK: - WMO -> Home Assistant Condition Mapper

    /// Maps WMO weather interpretation codes + daylight flag to standard Home Assistant `WeatherEntity` condition states.
    static func condition(
        forWMOCode wmoCode: Int?,
        isDay: Bool = true,
        precipitationMm: Double? = nil,
        temperatureC: Double? = nil,
        windSpeedMs: Double? = nil,
        cloudCoverPct: Double? = nil
    ) -> String {
        if let code = wmoCode {
            switch code {
            case 0, 1:
                return isDay ? "sunny" : "clear-night"
            case 2:
                return "partlycloudy"
            case 3:
                return "cloudy"
            case 45, 48:
                return "fog"
            case 51, 53, 55, 61, 63, 80, 81:
                return "rainy"
            case 56, 57, 66, 67, 68, 69:
                return "snowy-rainy"
            case 65, 82:
                return "pouring"
            case 71, 73, 75, 77, 85, 86:
                return "snowy"
            case 95:
                return "lightning-rainy"
            case 96, 99:
                return "hail"
            default:
                break
            }
        }
        if let rain = precipitationMm, rain.isFinite, rain >= ConsensusEngine.rainThreshold {
            if let temp = temperatureC, temp.isFinite, temp <= 0.5 { return "snowy" }
            return rain >= 2.5 ? "pouring" : "rainy"
        }
        if let wind = windSpeedMs, wind.isFinite, wind >= 10.8 {
            return "windy"
        }
        if let clouds = cloudCoverPct, clouds.isFinite {
            if clouds < 25 { return isDay ? "sunny" : "clear-night" }
            if clouds < 75 { return "partlycloudy" }
            return "cloudy"
        }
        return isDay ? "partlycloudy" : "clear-night"
    }

    // MARK: - HTTP/1.1 Request Parsing & Routing

    struct HTTPRequest: Equatable, Sendable {
        let method: String
        let path: String
        let queryItems: [String: String]
    }

    struct HTTPResponse: Equatable, Sendable {
        let statusCode: Int
        let reasonPhrase: String
        let body: Data
        let extraHeaders: [(String, String)]

        init(
            statusCode: Int,
            reasonPhrase: String,
            body: Data,
            extraHeaders: [(String, String)] = []
        ) {
            self.statusCode = statusCode
            self.reasonPhrase = reasonPhrase
            self.body = body
            self.extraHeaders = extraHeaders
        }

        static func == (lhs: HTTPResponse, rhs: HTTPResponse) -> Bool {
            lhs.statusCode == rhs.statusCode
                && lhs.reasonPhrase == rhs.reasonPhrase
                && lhs.body == rhs.body
                && lhs.extraHeaders.count == rhs.extraHeaders.count
                && zip(lhs.extraHeaders, rhs.extraHeaders).allSatisfy { $0.0 == $1.0 && $0.1 == $1.1 }
        }

        func serialized() -> Data {
            var lines = [
                "HTTP/1.1 \(statusCode) \(reasonPhrase)",
                "Content-Type: application/json; charset=utf-8",
                "Content-Length: \(body.count)",
                "Cache-Control: no-store",
                "X-Content-Type-Options: nosniff",
                "Connection: close",
            ]
            for (name, value) in extraHeaders {
                lines.append("\(name): \(value)")
            }
            var data = Data((lines.joined(separator: "\r\n") + "\r\n\r\n").utf8)
            data.append(body)
            return data
        }
    }

    enum ParseResult: Equatable, Sendable {
        case incomplete
        case request(HTTPRequest)
        case badRequest
        case payloadTooLarge
    }

    /// Parses an incoming HTTP/1.1 request buffer while enforcing `maxRequestBytes` (`8 KB`),
    /// strict HTTP/1.x request-line grammar, case-sensitive method tokens, valid percent-encoding,
    /// control-char / path-traversal / fragment rejection, and `+` query space decoding.
    static func parseRequest(_ data: Data, maxBytes: Int = maxRequestBytes) -> ParseResult {
        if data.count > maxBytes {
            return .payloadTooLarge
        }
        let headerTerminator = Data("\r\n\r\n".utf8)
        let lfTerminator = Data("\n\n".utf8)
        let endRange = data.range(of: headerTerminator) ?? data.range(of: lfTerminator)
        guard let endRange else {
            return .incomplete
        }
        let headerData = data[data.startIndex..<endRange.lowerBound]
        // Reject NUL bytes and illegal ASCII control characters in raw header block.
        for byte in headerData {
            if byte == 0x00 || byte == 0x7F || (byte < 0x20 && byte != 0x0D && byte != 0x0A && byte != 0x09) {
                return .badRequest
            }
        }
        // Extract the first ASCII line directly at the byte level so Swift's "\r\n" grapheme cluster
        // never prevents matching LF (0x0A).
        var firstLineSlice: Data.SubSequence
        if let lfIdx = headerData.firstIndex(of: 0x0A) {
            firstLineSlice = headerData[headerData.startIndex..<lfIdx]
            if let last = firstLineSlice.last, last == 0x0D {
                firstLineSlice = firstLineSlice.dropLast()
            }
        } else {
            firstLineSlice = headerData
        }
        guard !firstLineSlice.isEmpty else { return .badRequest }
        // Request line must contain only printable ASCII (`0x20...0x7E`), no tabs or control chars.
        guard firstLineSlice.allSatisfy({ $0 >= 0x20 && $0 <= 0x7E }),
              let firstLine = String(data: firstLineSlice, encoding: .utf8) else {
            return .badRequest
        }
        // Ensure entire header block is valid UTF-8 and reject request-smuggling body headers on GET/HEAD.
        guard let headerText = String(data: headerData, encoding: .utf8) else {
            return .badRequest
        }
        let headerLines = headerText.split(whereSeparator: \.isNewline) // "\r\n" is one Character.
        for rawHeader in headerLines.dropFirst() {
            guard let colon = rawHeader.firstIndex(of: ":") else { continue }
            let name = rawHeader[..<colon].trimmingCharacters(in: .whitespaces).lowercased()
            let value = rawHeader[rawHeader.index(after: colon)...].trimmingCharacters(in: .whitespaces)
            if name == "transfer-encoding" {
                return .badRequest
            }
            if name == "content-length" {
                guard let len = Int(value), len == 0 else {
                    return .badRequest
                }
            }
        }
        let parts = firstLine.split(separator: " ", omittingEmptySubsequences: false)
        guard parts.count == 3 else { return .badRequest }

        let method = String(parts[0])
        let rawTarget = String(parts[1])
        let httpVersion = String(parts[2])

        guard httpVersion == "HTTP/1.1" || httpVersion == "HTTP/1.0" else {
            return .badRequest
        }
        guard isValidHTTPToken(method) else { return .badRequest }
        guard rawTarget.hasPrefix("/"),
              !rawTarget.hasPrefix("//"),
              !rawTarget.contains("#"),
              !rawTarget.contains("\\"),
              hasValidPercentEncoding(rawTarget) else {
            return .badRequest
        }

        let rawPath: String
        let rawQuery: String?
        if let qIdx = rawTarget.firstIndex(of: "?") {
            rawPath = String(rawTarget[..<qIdx])
            rawQuery = String(rawTarget[rawTarget.index(after: qIdx)...])
        } else {
            rawPath = rawTarget
            rawQuery = nil
        }

        guard let decodedPath = rawPath.removingPercentEncoding,
              decodedPath.hasPrefix("/"),
              !decodedPath.contains("\\"),
              !containsControlScalars(decodedPath),
              !containsDotDotSegment(rawPath),
              !containsDotDotSegment(decodedPath) else {
            return .badRequest
        }

        var query: [String: String] = [:]
        if let rawQuery, !rawQuery.isEmpty {
            for pair in rawQuery.split(separator: "&", omittingEmptySubsequences: true) {
                let rawKey: String
                let rawVal: String
                if let eq = pair.firstIndex(of: "=") {
                    rawKey = String(pair[..<eq])
                    rawVal = String(pair[pair.index(after: eq)...])
                } else {
                    rawKey = String(pair)
                    rawVal = ""
                }
                guard let key = decodeQueryComponent(rawKey),
                      let val = decodeQueryComponent(rawVal),
                      !containsControlScalars(key),
                      !containsControlScalars(val) else {
                    return .badRequest
                }
                if !key.isEmpty {
                    query[key] = val
                }
            }
        }

        let normalizedPath: String = {
            if decodedPath.count > 1 && decodedPath.hasSuffix("/") {
                return String(decodedPath.dropLast())
            }
            return decodedPath
        }()
        return .request(HTTPRequest(method: method, path: normalizedPath, queryItems: query))
    }

    private static func isValidHTTPToken(_ s: String) -> Bool {
        guard !s.isEmpty, s.count <= 32 else { return false }
        for b in s.utf8 {
            let isAlphaNum = (b >= 0x30 && b <= 0x39) || (b >= 0x41 && b <= 0x5A) || (b >= 0x61 && b <= 0x7A)
            let isTCharPunct = b == 0x21 || b == 0x23 || b == 0x24 || b == 0x25 || b == 0x26
                || b == 0x27 || b == 0x2A || b == 0x2B || b == 0x2D || b == 0x2E
                || b == 0x5E || b == 0x5F || b == 0x60 || b == 0x7C || b == 0x7E
            if !isAlphaNum && !isTCharPunct { return false }
        }
        return true
    }

    private static func isHexASCII(_ b: UInt8) -> Bool {
        (b >= 0x30 && b <= 0x39) || (b >= 0x41 && b <= 0x46) || (b >= 0x61 && b <= 0x66)
    }

    private static func hasValidPercentEncoding(_ s: String) -> Bool {
        let bytes = Array(s.utf8)
        var i = 0
        while i < bytes.count {
            if bytes[i] == 0x25 { // '%'
                guard i + 2 < bytes.count, isHexASCII(bytes[i + 1]), isHexASCII(bytes[i + 2]) else {
                    return false
                }
                i += 3
            } else {
                i += 1
            }
        }
        return true
    }

    private static func containsControlScalars(_ s: String) -> Bool {
        s.unicodeScalars.contains { $0.value < 0x20 || $0.value == 0x7F }
    }

    private static func containsDotDotSegment(_ path: String) -> Bool {
        path.split(separator: "/").contains { $0 == ".." }
    }

    private static func decodeQueryComponent(_ raw: String) -> String? {
        raw.replacingOccurrences(of: "+", with: " ").removingPercentEncoding
    }

    /// Routes an already-parsed HTTP request against `snapshot` and `remoteHost`.
    static func route(
        _ request: HTTPRequest,
        remoteHost: String?,
        snapshot: HomeAssistantSnapshot
    ) -> HTTPResponse {
        guard isAllowedClientIP(remoteHost) else {
            return errorResponse(status: 403, reason: "Forbidden", code: "forbidden")
        }
        guard request.method == "GET" else {
            return errorResponse(
                status: 405,
                reason: "Method Not Allowed",
                code: "method_not_allowed",
                extraHeaders: [("Allow", "GET")]
            )
        }

        let cityQuery = request.queryItems["city"]?.trimmingCharacters(in: .whitespacesAndNewlines)
        let explicitCityQuery = (cityQuery?.isEmpty == false) ? cityQuery : nil

        switch request.path {
        case "/api/v1/health":
            return jsonResponse(snapshot.buildHealthResponse())
        case "/api/v1/cities":
            return jsonResponse(snapshot.buildCitiesResponse())
        case "/api/v1/weather":
            if let response = snapshot.buildWeatherResponse(cityQuery: explicitCityQuery) {
                return jsonResponse(response)
            }
            return errorResponse(status: 404, reason: "Not Found", code: "city_not_found")
        case "/api/v1/accuracy":
            if let response = snapshot.buildAccuracyResponse(cityQuery: explicitCityQuery) {
                return jsonResponse(response)
            }
            return errorResponse(status: 404, reason: "Not Found", code: "city_not_found")
        default:
            return errorResponse(status: 404, reason: "Not Found", code: "not_found")
        }
    }

    /// Convenience helper combining `parseRequest` and `route`.
    static func handleRawRequest(
        _ data: Data,
        remoteHost: String?,
        snapshot: HomeAssistantSnapshot
    ) -> HTTPResponse {
        guard isAllowedClientIP(remoteHost) else {
            return errorResponse(status: 403, reason: "Forbidden", code: "forbidden")
        }
        switch parseRequest(data) {
        case .payloadTooLarge:
            return errorResponse(status: 413, reason: "Payload Too Large", code: "payload_too_large")
        case .badRequest, .incomplete:
            return errorResponse(status: 400, reason: "Bad Request", code: "bad_request")
        case let .request(req):
            return route(req, remoteHost: remoteHost, snapshot: snapshot)
        }
    }

    private struct ErrorPayload: Codable {
        let error: String
    }

    static func errorResponse(
        status: Int,
        reason: String,
        code: String,
        extraHeaders: [(String, String)] = []
    ) -> HTTPResponse {
        let body = (try? JSONEncoder().encode(ErrorPayload(error: code))) ?? Data("{\"error\":\"\(code)\"}".utf8)
        return HTTPResponse(statusCode: status, reasonPhrase: reason, body: body, extraHeaders: extraHeaders)
    }

    private static func jsonResponse<T: Encodable>(_ payload: T) -> HTTPResponse {
        let encoder = JSONEncoder()
        encoder.outputFormatting = [.sortedKeys]
        guard let body = try? encoder.encode(payload) else {
            return errorResponse(status: 500, reason: "Internal Server Error", code: "encoding_error")
        }
        return HTTPResponse(statusCode: 200, reasonPhrase: "OK", body: body)
    }

    // MARK: - Formatting Helpers

    private static let isoLock = NSLock()
    private static let isoFormatter: ISO8601DateFormatter = {
        let f = ISO8601DateFormatter()
        f.timeZone = TimeZone(secondsFromGMT: 0)
        f.formatOptions = [.withInternetDateTime]
        return f
    }()

    static func iso8601UTC(_ date: Date) -> String {
        isoLock.lock()
        defer { isoLock.unlock() }
        return isoFormatter.string(from: date)
    }

    static func finite(_ value: Double?, decimals: Int = 2) -> Double? {
        guard let value, value.isFinite else { return nil }
        let factor = pow(10.0, Double(decimals))
        let rounded = (value * factor).rounded() / factor + 0.0
        return rounded.isFinite ? rounded : nil
    }
}

// MARK: - Wire JSON Payloads (No Secrets Ever)

struct HAHealthResponse: Codable, Equatable, Sendable {
    let schemaVersion: Int
    let status: String
    let service: String
    let platform: String
    let appVersion: String
    let deviceName: String
    let peerCount: Int
    let accuracyMeshActive: Bool
    let activeCity: String?
    let timestamp: String
}

struct HACityItem: Codable, Equatable, Sendable {
    let id: String
    let coordKey: String
    let name: String
    let region: String?
    let country: String?
    let latitude: Double
    let longitude: Double
    let timezone: String?
    let isActive: Bool
}

struct HACitiesResponse: Codable, Equatable, Sendable {
    let activeCityId: String?
    let cities: [HACityItem]
}

struct HAModelSnapshot: Codable, Equatable, Sendable {
    let id: String
    let name: String
    let shortName: String?
    let temperatureC: Double?
    let windSpeedMs: Double?
    let precipitationMm: Double?
    let cloudCoverPct: Double?
    let wmoCode: Int?
    let weight: Double?
}

struct HACurrentWeather: Codable, Equatable, Sendable {
    let temperatureC: Double?
    let apparentTemperatureC: Double?
    let humidityPct: Double?
    let windSpeedMs: Double?
    let windDirectionDeg: Double?
    let windGustMs: Double?
    let pressureHpa: Double?
    let pressureTrend3hHpa: Double?
    let cloudCoverPct: Double?
    let precipitationMm: Double?
    let precipitationProbabilityPct: Double?
    let uvIndex: Double?
    let uvPeakToday: Double?
    let wmoCode: Int?
    let isDay: Bool?
    let condition: String?
    let temperatureSpreadC: Double?
    let agreement: String?
    let activeModelCount: Int
    let models: [HAModelSnapshot]
}

struct HARainApproaching: Codable, Equatable, Sendable {
    let approaching: Bool
    let minutesUntilRain: Int?
    let rainyModels: Int?
    let totalModels: Int?
    let summary: String?
}

struct HAOutdoorWindow: Codable, Equatable, Sendable {
    let summary: String?
    let startTime: String?
    let endTime: String?
    let score: Int?
}

struct HAAirQuality: Codable, Equatable, Sendable {
    let eaqi: Int?
    let usAqi: Int?
    let category: String?
    let pm25: Double?
    let pm10: Double?
    let o3: Double?
    let no2: Double?
}

struct HASolar: Codable, Equatable, Sendable {
    let sunrise: String?
    let sunset: String?
    let daylightMinutes: Int?
    let elevationDeg: Double?
    let isDaylight: Bool?
}

struct HAAdvisory: Codable, Equatable, Sendable {
    let id: String?
    let title: String
    let severity: String
    let category: String?
    let summary: String?
}

struct HAModelAccuracy: Codable, Equatable, Sendable {
    let id: String
    let name: String
    let score: Double
    let weight: Double?
    let tempMaeC: Double?
    let samples: Int?
}

struct HAAccuracySummary: Codable, Equatable, Sendable {
    let meshActive: Bool
    let leaderModelId: String?
    let leaderModelName: String?
    let leaderScore: Double?
    let totalSamples: Int?
    let models: [HAModelAccuracy]
}

struct HAHourlyPoint: Codable, Equatable, Sendable {
    let datetime: String
    let temperatureC: Double?
    let apparentTemperatureC: Double?
    let precipitationMm: Double?
    let precipitationProbabilityPct: Double?
    let windSpeedMs: Double?
    let windDirectionDeg: Double?
    let humidityPct: Double?
    let cloudCoverPct: Double?
    let pressureHpa: Double?
    let uvIndex: Double?
    let wmoCode: Int?
    let isDay: Bool?
    let condition: String?
    let temperatureSpreadC: Double?
}

struct HADailyPoint: Codable, Equatable, Sendable {
    let datetime: String
    let temperatureMaxC: Double?
    let temperatureMinC: Double?
    let precipitationMm: Double?
    let precipitationProbabilityPct: Double?
    let windSpeedMs: Double?
    let windDirectionDeg: Double?
    let uvIndexMax: Double?
    let wmoCode: Int?
    let condition: String?
    let temperatureSpreadC: Double?
}

struct HAWeatherResponse: Codable, Equatable, Sendable {
    let schemaVersion: Int
    let updatedAt: String
    let sourceDevice: String
    let sourcePlatform: String
    let peerCount: Int
    let accuracyWeighted: Bool
    let city: HACityItem
    let current: HACurrentWeather
    let rainApproaching: HARainApproaching?
    let outdoorWindow: HAOutdoorWindow?
    let airQuality: HAAirQuality?
    let solar: HASolar?
    let advisories: [HAAdvisory]
    let accuracy: HAAccuracySummary?
    let hourly: [HAHourlyPoint]
    let daily: [HADailyPoint]
}

struct HAAccuracyCity: Codable, Equatable, Sendable {
    let coordKey: String
    let cityName: String
    let leaderModelId: String?
    let leaderModelName: String?
    let leaderScore: Double?
    let totalSamples: Int?
    let models: [HAModelAccuracy]
}

struct HAAccuracyResponse: Codable, Equatable, Sendable {
    let schemaVersion: Int
    let updatedAt: String
    let meshActive: Bool
    let peerCount: Int
    let cities: [HAAccuracyCity]
}

// MARK: - Pure Core Snapshot Builder

/// Pure-Core immutable data snapshot handed to `HomeAssistantAPI` to serve HTTP requests.
/// Intentionally contains ZERO credentials, API keys, or sync passphrases.
struct HomeAssistantSnapshot: Sendable {
    struct CityAccuracyEntry: Sendable {
        let city: City
        let coordKey: String
        let report: AccuracyReport
    }

    var appVersion: String
    var deviceName: String
    var platform: String = HomeAssistantAPI.platformName
    var peerCount: Int
    var accuracyMeshActive: Bool
    var accuracyWeighted: Bool
    var activeCity: City?
    var cities: [City]
    var comparison: Comparison?
    var extendedComparison: Comparison?
    var days: [DailyOutlook]
    var daylight: [Bool]
    var rainNowcast: RainNowcast?
    var outdoorWindow: OutdoorWindow?
    var outdoorPreset: OutdoorPreset
    var airQuality: AirQualityForecast?
    var pressureHistory48h: PressureHistory48h?
    var advisories: [WeatherAdvisory]
    var activeAccuracy: AccuracyReport?
    var cityAccuracies: [CityAccuracyEntry]
    var cityGlances: [Int: CityGlance]
    var lastUpdated: Date?
    var now: Date

    init(
        appVersion: String = HomeAssistantAPI.fallbackVersion,
        deviceName: String = "Mac",
        platform: String = HomeAssistantAPI.platformName,
        peerCount: Int = 0,
        accuracyMeshActive: Bool = false,
        accuracyWeighted: Bool = false,
        activeCity: City? = nil,
        cities: [City] = [],
        comparison: Comparison? = nil,
        extendedComparison: Comparison? = nil,
        days: [DailyOutlook] = [],
        daylight: [Bool] = [],
        rainNowcast: RainNowcast? = nil,
        outdoorWindow: OutdoorWindow? = nil,
        outdoorPreset: OutdoorPreset = .general,
        airQuality: AirQualityForecast? = nil,
        pressureHistory48h: PressureHistory48h? = nil,
        advisories: [WeatherAdvisory] = [],
        activeAccuracy: AccuracyReport? = nil,
        cityAccuracies: [CityAccuracyEntry] = [],
        cityGlances: [Int: CityGlance] = [:],
        lastUpdated: Date? = nil,
        now: Date = Date()
    ) {
        self.appVersion = appVersion
        self.deviceName = deviceName
        self.platform = platform
        self.peerCount = max(peerCount, 0)
        self.accuracyMeshActive = accuracyMeshActive
        self.accuracyWeighted = accuracyWeighted
        self.activeCity = activeCity
        self.cities = cities
        self.comparison = comparison
        self.extendedComparison = extendedComparison
        self.days = days
        self.daylight = daylight
        self.rainNowcast = rainNowcast
        self.outdoorWindow = outdoorWindow
        self.outdoorPreset = outdoorPreset
        self.airQuality = airQuality
        self.pressureHistory48h = pressureHistory48h
        self.advisories = advisories
        self.activeAccuracy = activeAccuracy
        self.cityAccuracies = cityAccuracies
        self.cityGlances = cityGlances
        self.lastUpdated = lastUpdated
        self.now = now
    }

    func buildHealthResponse() -> HAHealthResponse {
        HAHealthResponse(
            schemaVersion: HomeAssistantAPI.schemaVersion,
            status: "ok",
            service: HomeAssistantAPI.serviceName,
            platform: platform,
            appVersion: appVersion,
            deviceName: deviceName,
            peerCount: peerCount,
            accuracyMeshActive: accuracyMeshActive,
            activeCity: activeCity?.name,
            timestamp: HomeAssistantAPI.iso8601UTC(now)
        )
    }

    func buildCitiesResponse() -> HACitiesResponse {
        let allCities = deduplicatedCities()
        let items = allCities.map { makeCityItem($0) }
        return HACitiesResponse(
            activeCityId: activeCity.map { String($0.id) },
            cities: items
        )
    }

    func buildWeatherResponse(cityQuery: String?) -> HAWeatherResponse? {
        let targetCity: City?
        if let cityQuery {
            targetCity = matchCity(query: cityQuery, in: deduplicatedCities())
        } else {
            targetCity = activeCity ?? deduplicatedCities().first
        }
        guard let targetCity else { return nil }

        let isActiveTarget = activeCity.map { $0.id == targetCity.id } ?? false
        let targetCoordKey = AccuracyStore.canonicalCoordKey(latitude: targetCity.latitude, longitude: targetCity.longitude)
        let cityItem = makeCityItem(targetCity)
        let updatedDate = lastUpdated ?? now

        let targetReport: AccuracyReport? = {
            if isActiveTarget, let activeAccuracy { return activeAccuracy }
            return cityAccuracies.first(where: { AccuracyStore.coordKeysMatch($0.coordKey, targetCoordKey) })?.report
        }()
        let accuracySummary = targetReport.map { makeAccuracySummary($0) }

        let solarDay = Solar.day(
            at: now,
            latitude: targetCity.latitude,
            longitude: targetCity.longitude,
            timeZone: targetCity.timeZone
        )
        let solarPayload = HASolar(
            sunrise: solarDay.sunrise.map(HomeAssistantAPI.iso8601UTC),
            sunset: solarDay.sunset.map(HomeAssistantAPI.iso8601UTC),
            daylightMinutes: solarDay.daylightMinutes,
            elevationDeg: HomeAssistantAPI.finite(solarDay.currentElevation, decimals: 1),
            isDaylight: solarDay.isDaylight
        )

        guard isActiveTarget, let comparison, !comparison.consensus.isEmpty else {
            // Secondary saved city fallback: serve cached glance + accuracy + solar cleanly.
            let glance = cityGlances[targetCity.id]
            let isDayNow = solarDay.isDaylight
            let current = HACurrentWeather(
                temperatureC: HomeAssistantAPI.finite(glance?.temperature?.median, decimals: 2),
                apparentTemperatureC: nil,
                humidityPct: nil,
                windSpeedMs: nil,
                windDirectionDeg: nil,
                windGustMs: nil,
                pressureHpa: nil,
                pressureTrend3hHpa: nil,
                cloudCoverPct: nil,
                precipitationMm: nil,
                precipitationProbabilityPct: nil,
                uvIndex: nil,
                uvPeakToday: nil,
                wmoCode: nil,
                isDay: isDayNow,
                condition: HomeAssistantAPI.condition(
                    forWMOCode: nil,
                    isDay: isDayNow,
                    precipitationMm: (glance?.rainOutlook?.rainyModels ?? 0) > 0 ? 0.5 : 0.0,
                    temperatureC: glance?.temperature?.median
                ),
                temperatureSpreadC: HomeAssistantAPI.finite(glance?.temperature?.spread, decimals: 2),
                agreement: (glance?.confidence ?? .medium).rawValueString,
                activeModelCount: glance?.temperature?.count ?? 0,
                models: []
            )
            return HAWeatherResponse(
                schemaVersion: HomeAssistantAPI.schemaVersion,
                updatedAt: HomeAssistantAPI.iso8601UTC(glance?.fetchedAt ?? updatedDate),
                sourceDevice: deviceName,
                sourcePlatform: platform,
                peerCount: peerCount,
                accuracyWeighted: accuracyWeighted,
                city: cityItem,
                current: current,
                rainApproaching: nil,
                outdoorWindow: nil,
                airQuality: nil,
                solar: solarPayload,
                advisories: [],
                accuracy: accuracySummary,
                hourly: [],
                daily: []
            )
        }

        let currentConsensus = comparison.consensus[0]
        let isDayNow = daylight.first ?? solarDay.isDaylight
        let currentWMO = consensusWMOCode(in: comparison, at: 0)
        let currentWeights = comparison.modelWeights

        let modelSnapshots: [HAModelSnapshot] = comparison.modelIDs.map { localID in
            let canonicalID = SyncAccuracySnapshot.canonicalModelID(localID)
            let catalog = WeatherModel.named(localID)
            let sample = comparison.sample(localID, at: 0)
            return HAModelSnapshot(
                id: canonicalID,
                name: catalog?.name ?? localID,
                shortName: catalog?.shortName,
                temperatureC: HomeAssistantAPI.finite(sample.flatMap { ConsensusEngine.sanitizedMetricValue($0, metric: .temperature) }, decimals: 2),
                windSpeedMs: HomeAssistantAPI.finite(sample.flatMap { ConsensusEngine.sanitizedMetricValue($0, metric: .wind) }, decimals: 2),
                precipitationMm: HomeAssistantAPI.finite(sample?.rainAmount, decimals: 2),
                cloudCoverPct: HomeAssistantAPI.finite(sample.flatMap { ConsensusEngine.sanitizedMetricValue($0, metric: .clouds) }, decimals: 1),
                wmoCode: sample?.weatherCode,
                weight: HomeAssistantAPI.finite(currentWeights[localID], decimals: 3)
            )
        }

        let pressureTrend3h: Double? = {
            if let delta = pressureHistory48h?.points.first(where: { $0.hourIndex == 3 })?.delta3hHpa {
                return HomeAssistantAPI.finite(delta, decimals: 2)
            }
            if comparison.consensus.count >= 4,
               let p0 = comparison.consensus[0].surfacePressure,
               let p3 = comparison.consensus[3].surfacePressure,
               p0.isFinite, p3.isFinite {
                return HomeAssistantAPI.finite(p3 - p0, decimals: 2)
            }
            return nil
        }()

        let uvPeakToday: Double? = {
            let todayEnd = min(days.first?.hours.upperBound ?? 24, comparison.consensus.count)
            guard todayEnd > 0 else { return nil }
            let vals = comparison.consensus[0..<todayEnd].compactMap(\.uvIndex).filter(\.isFinite)
            return HomeAssistantAPI.finite(vals.max(), decimals: 1)
        }()

        let currentWeather = HACurrentWeather(
            temperatureC: HomeAssistantAPI.finite(currentConsensus[.temperature]?.median, decimals: 2),
            apparentTemperatureC: HomeAssistantAPI.finite(currentConsensus.apparentTemperature, decimals: 2),
            humidityPct: HomeAssistantAPI.finite(currentConsensus.humidity, decimals: 1),
            windSpeedMs: HomeAssistantAPI.finite(currentConsensus[.wind]?.median, decimals: 2),
            windDirectionDeg: HomeAssistantAPI.finite(currentConsensus.windDirection, decimals: 1),
            windGustMs: HomeAssistantAPI.finite(currentConsensus.windGusts?.median, decimals: 2),
            pressureHpa: HomeAssistantAPI.finite(currentConsensus.surfacePressure, decimals: 1),
            pressureTrend3hHpa: pressureTrend3h,
            cloudCoverPct: HomeAssistantAPI.finite(currentConsensus[.clouds]?.median, decimals: 1),
            precipitationMm: HomeAssistantAPI.finite(currentConsensus[.rain]?.median, decimals: 2),
            precipitationProbabilityPct: HomeAssistantAPI.finite(currentConsensus.precipitationProbability, decimals: 1),
            uvIndex: HomeAssistantAPI.finite(currentConsensus.uvIndex, decimals: 1),
            uvPeakToday: uvPeakToday,
            wmoCode: currentWMO,
            isDay: isDayNow,
            condition: HomeAssistantAPI.condition(
                forWMOCode: currentWMO,
                isDay: isDayNow,
                precipitationMm: currentConsensus[.rain]?.median,
                temperatureC: currentConsensus[.temperature]?.median,
                windSpeedMs: currentConsensus[.wind]?.median,
                cloudCoverPct: currentConsensus[.clouds]?.median
            ),
            temperatureSpreadC: currentConsensus[.temperature].flatMap { $0.count >= 2 ? HomeAssistantAPI.finite($0.spread, decimals: 2) : nil },
            agreement: currentConsensus.confidence?.rawValueString,
            activeModelCount: comparison.modelIDs.count,
            models: modelSnapshots
        )

        let rainPayload: HARainApproaching = {
            if let rainNowcast {
                let mins = max(rainNowcast.minutesUntilStart, 0)
                let summary = mins <= 5
                    ? "\(rainNowcast.intensityTier.label) rain starting now"
                    : "\(rainNowcast.intensityTier.label) rain in ~\(mins) min"
                return HARainApproaching(
                    approaching: true,
                    minutesUntilRain: mins,
                    rainyModels: rainNowcast.rainyModels,
                    totalModels: rainNowcast.totalModels,
                    summary: summary
                )
            }
            let outlook = ConsensusEngine.rainOutlook(in: comparison, hours: 2)
            return HARainApproaching(
                approaching: false,
                minutesUntilRain: nil,
                rainyModels: outlook?.rainyModels,
                totalModels: outlook?.totalModels,
                summary: nil
            )
        }()

        let outdoorPayload: HAOutdoorWindow? = outdoorWindow.map { win in
            let labels = TimeLabels(timeZone: targetCity.timeZone, uses24Hours: true)
            let score: Int = {
                switch win.confidence {
                case .high: return 90
                case .medium: return 70
                case .low: return 50
                }
            }()
            return HAOutdoorWindow(
                summary: "\(outdoorPreset.windowTitle): \(labels.time(win.start))–\(labels.time(win.end))",
                startTime: HomeAssistantAPI.iso8601UTC(win.start),
                endTime: HomeAssistantAPI.iso8601UTC(win.end),
                score: score
            )
        }

        let aqPayload: HAAirQuality? = airQuality?.point(nearestTo: comparison.grid.start).map { pt in
            let category: String? = {
                if let eaqi = pt.europeanAQI {
                    return AirQualityMetrics.categoryLabel(aqi: eaqi, scale: .european)
                }
                if let us = pt.usAQI {
                    return AirQualityMetrics.categoryLabel(aqi: us, scale: .us)
                }
                return nil
            }()
            return HAAirQuality(
                eaqi: pt.europeanAQI,
                usAqi: pt.usAQI,
                category: category,
                pm25: HomeAssistantAPI.finite(pt.pm25, decimals: 1),
                pm10: HomeAssistantAPI.finite(pt.pm10, decimals: 1),
                o3: HomeAssistantAPI.finite(pt.ozone, decimals: 1),
                no2: nil
            )
        }

        let advisoryPayloads: [HAAdvisory] = advisories.map { adv in
            let severityText: String = {
                switch adv.severity {
                case .moderate: return "moderate"
                case .severe: return "severe"
                case .extreme: return "extreme"
                }
            }()
            return HAAdvisory(
                id: adv.id,
                title: adv.title,
                severity: severityText,
                category: adv.kind.rawValue,
                summary: adv.summary
            )
        }

        let hourlyLimit = min(comparison.grid.size, HomeAssistantAPI.maxHourlyPoints)
        let hourlyPayloads: [HAHourlyPoint] = (0..<hourlyLimit).map { i in
            let c = comparison.consensus[i]
            let t = comparison.grid.time(at: i)
            let isDayHour = daylight.indices.contains(i)
                ? daylight[i]
                : Solar.isDaylight(at: t.addingTimeInterval(1800), latitude: targetCity.latitude, longitude: targetCity.longitude)
            let wmo = consensusWMOCode(in: comparison, at: i)
            return HAHourlyPoint(
                datetime: HomeAssistantAPI.iso8601UTC(t),
                temperatureC: HomeAssistantAPI.finite(c[.temperature]?.median, decimals: 2),
                apparentTemperatureC: HomeAssistantAPI.finite(c.apparentTemperature, decimals: 2),
                precipitationMm: HomeAssistantAPI.finite(c[.rain]?.median, decimals: 2),
                precipitationProbabilityPct: HomeAssistantAPI.finite(c.precipitationProbability, decimals: 1),
                windSpeedMs: HomeAssistantAPI.finite(c[.wind]?.median, decimals: 2),
                windDirectionDeg: HomeAssistantAPI.finite(c.windDirection, decimals: 1),
                humidityPct: HomeAssistantAPI.finite(c.humidity, decimals: 1),
                cloudCoverPct: HomeAssistantAPI.finite(c[.clouds]?.median, decimals: 1),
                pressureHpa: HomeAssistantAPI.finite(c.surfacePressure, decimals: 1),
                uvIndex: HomeAssistantAPI.finite(c.uvIndex, decimals: 1),
                wmoCode: wmo,
                isDay: isDayHour,
                condition: HomeAssistantAPI.condition(
                    forWMOCode: wmo,
                    isDay: isDayHour,
                    precipitationMm: c[.rain]?.median,
                    temperatureC: c[.temperature]?.median,
                    windSpeedMs: c[.wind]?.median,
                    cloudCoverPct: c[.clouds]?.median
                ),
                temperatureSpreadC: HomeAssistantAPI.finite(c[.temperature]?.spread, decimals: 2)
            )
        }

        let dailyComp = extendedComparison ?? comparison
        let dailyPayloads: [HADailyPoint] = days.prefix(HomeAssistantAPI.maxDailyPoints).map { day in
            let range = day.hours
            let clampedLower = min(max(range.lowerBound, 0), dailyComp.consensus.count)
            let clampedUpper = min(max(range.upperBound, clampedLower), dailyComp.consensus.count)
            let slice = dailyComp.consensus[clampedLower..<clampedUpper]
            let winds = slice.compactMap { $0[.wind]?.median }.filter(\.isFinite)
            let windDirs = slice.compactMap(\.windDirection).filter(\.isFinite)
            let precipProbs = slice.compactMap(\.precipitationProbability).filter(\.isFinite)
            let uvs = slice.compactMap(\.uvIndex).filter(\.isFinite)
            let clouds = slice.compactMap { $0[.clouds]?.median }.filter(\.isFinite)
            let dayWMO = dominantDailyWMOCode(in: dailyComp, hours: clampedLower..<clampedUpper)
            let maxWind = winds.max()
            let avgClouds = clouds.isEmpty ? nil : clouds.reduce(0, +) / Double(clouds.count)
            let precipTotal = day.precipitationEnvelope?.median ?? day.precipitation
            return HADailyPoint(
                datetime: HomeAssistantAPI.iso8601UTC(day.start),
                temperatureMaxC: HomeAssistantAPI.finite(day.high?.median, decimals: 2),
                temperatureMinC: HomeAssistantAPI.finite(day.low?.median, decimals: 2),
                precipitationMm: HomeAssistantAPI.finite(precipTotal, decimals: 2),
                precipitationProbabilityPct: HomeAssistantAPI.finite(precipProbs.max(), decimals: 1),
                windSpeedMs: HomeAssistantAPI.finite(maxWind, decimals: 2),
                windDirectionDeg: HomeAssistantAPI.finite(windDirs.first, decimals: 1),
                uvIndexMax: HomeAssistantAPI.finite(uvs.max(), decimals: 1),
                wmoCode: dayWMO,
                condition: HomeAssistantAPI.condition(
                    forWMOCode: dayWMO,
                    isDay: true,
                    precipitationMm: precipTotal,
                    temperatureC: day.high?.median,
                    windSpeedMs: maxWind,
                    cloudCoverPct: avgClouds
                ),
                temperatureSpreadC: HomeAssistantAPI.finite(day.high?.spread, decimals: 2)
            )
        }

        return HAWeatherResponse(
            schemaVersion: HomeAssistantAPI.schemaVersion,
            updatedAt: HomeAssistantAPI.iso8601UTC(updatedDate),
            sourceDevice: deviceName,
            sourcePlatform: platform,
            peerCount: peerCount,
            accuracyWeighted: comparison.isAccuracyWeighted,
            city: cityItem,
            current: currentWeather,
            rainApproaching: rainPayload,
            outdoorWindow: outdoorPayload,
            airQuality: aqPayload,
            solar: solarPayload,
            advisories: advisoryPayloads,
            accuracy: accuracySummary,
            hourly: hourlyPayloads,
            daily: dailyPayloads
        )
    }

    func buildAccuracyResponse(cityQuery: String?) -> HAAccuracyResponse? {
        var entries = cityAccuracies
        if entries.isEmpty, let activeCity, let activeAccuracy {
            entries = [
                CityAccuracyEntry(
                    city: activeCity,
                    coordKey: AccuracyStore.canonicalCoordKey(latitude: activeCity.latitude, longitude: activeCity.longitude),
                    report: activeAccuracy
                ),
            ]
        }

        let filtered: [CityAccuracyEntry]
        if let cityQuery {
            let matchedCity = matchCity(query: cityQuery, in: entries.map(\.city) + deduplicatedCities())
            guard let matchedCity else { return nil }
            let targetCoordKey = AccuracyStore.canonicalCoordKey(latitude: matchedCity.latitude, longitude: matchedCity.longitude)
            let matchedEntries = entries.filter { AccuracyStore.coordKeysMatch($0.coordKey, targetCoordKey) }
            if matchedEntries.isEmpty {
                filtered = [CityAccuracyEntry(city: matchedCity, coordKey: targetCoordKey, report: AccuracyReport())]
            } else {
                filtered = matchedEntries
            }
        } else {
            filtered = entries
        }

        let cityPayloads = filtered.map { entry -> HAAccuracyCity in
            let summary = makeAccuracySummary(entry.report)
            return HAAccuracyCity(
                coordKey: entry.coordKey,
                cityName: entry.city.name,
                leaderModelId: summary.leaderModelId,
                leaderModelName: summary.leaderModelName,
                leaderScore: summary.leaderScore,
                totalSamples: summary.totalSamples,
                models: summary.models
            )
        }

        return HAAccuracyResponse(
            schemaVersion: HomeAssistantAPI.schemaVersion,
            updatedAt: HomeAssistantAPI.iso8601UTC(now),
            meshActive: accuracyMeshActive,
            peerCount: peerCount,
            cities: cityPayloads
        )
    }

    // MARK: - Helpers

    private func deduplicatedCities() -> [City] {
        var result: [City] = []
        if let activeCity {
            result.append(activeCity)
        }
        for city in cities where !result.contains(where: { $0.id == city.id }) {
            result.append(city)
        }
        return result
    }

    private func makeCityItem(_ city: City) -> HACityItem {
        HACityItem(
            id: String(city.id),
            coordKey: AccuracyStore.canonicalCoordKey(latitude: city.latitude, longitude: city.longitude),
            name: city.name,
            region: city.region,
            country: city.country,
            latitude: HomeAssistantAPI.finite(city.latitude, decimals: 4) ?? 0,
            longitude: HomeAssistantAPI.finite(city.longitude, decimals: 4) ?? 0,
            timezone: city.timeZoneID,
            isActive: activeCity?.id == city.id
        )
    }

    private func matchCity(query: String, in candidates: [City]) -> City? {
        let trimmed = query.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return nil }
        if let byID = candidates.first(where: { String($0.id) == trimmed }) {
            return byID
        }
        if let byCoord = candidates.first(where: {
            AccuracyStore.coordKeysMatch(
                AccuracyStore.canonicalCoordKey(latitude: $0.latitude, longitude: $0.longitude),
                trimmed
            )
        }) {
            return byCoord
        }
        let folded = City.normalizedText(trimmed)
        if let byExactName = candidates.first(where: { City.normalizedText($0.name) == folded }) {
            return byExactName
        }
        return candidates.first(where: { $0.name.caseInsensitiveCompare(trimmed) == .orderedSame })
    }

    private func makeAccuracySummary(_ report: AccuracyReport) -> HAAccuracySummary {
        let weights = AccuracyEngine.modelWeights(from: report)
        let ranking = report.ranking(of: .overall)
        let leaderItem = ranking.first(where: { $0.rank == 1 })
        let leaderCanonicalID = leaderItem.map { SyncAccuracySnapshot.canonicalModelID($0.modelID) }
        let leaderName = leaderItem.map { WeatherModel.named($0.modelID)?.name ?? $0.modelID }
        let totalSamples = report.models.reduce(0) { $0 + $1.sampleCount }

        let modelPayloads: [HAModelAccuracy] = report.models.map { m in
            let canonicalID = SyncAccuracySnapshot.canonicalModelID(m.modelID)
            let name = WeatherModel.named(m.modelID)?.name ?? m.modelID
            return HAModelAccuracy(
                id: canonicalID,
                name: name,
                score: HomeAssistantAPI.finite(m.score, decimals: 1) ?? 0,
                weight: HomeAssistantAPI.finite(weights[m.modelID], decimals: 3),
                tempMaeC: HomeAssistantAPI.finite(m.temperatureError, decimals: 2),
                samples: m.sampleCount
            )
        }

        return HAAccuracySummary(
            meshActive: accuracyMeshActive,
            leaderModelId: leaderCanonicalID,
            leaderModelName: leaderName,
            leaderScore: HomeAssistantAPI.finite(leaderItem?.score, decimals: 1),
            totalSamples: totalSamples,
            models: modelPayloads
        )
    }

    private func consensusWMOCode(in comparison: Comparison, at index: Int) -> Int? {
        let codes = comparison.modelIDs.compactMap { comparison.sample($0, at: index)?.weatherCode }
        guard !codes.isEmpty else { return nil }
        var freq: [Int: Int] = [:]
        for code in codes { freq[code, default: 0] += 1 }
        return freq.max { lhs, rhs in
            if lhs.value != rhs.value { return lhs.value < rhs.value }
            return lhs.key < rhs.key
        }?.key
    }

    private func dominantDailyWMOCode(in comparison: Comparison, hours: Range<Int>) -> Int? {
        var codes: [Int] = []
        for h in hours {
            if let code = consensusWMOCode(in: comparison, at: h) {
                codes.append(code)
            }
        }
        guard !codes.isEmpty else { return nil }
        // Prioritize severe/rainy WMO codes when present during the day, otherwise mode.
        if let storm = codes.filter({ $0 >= 95 }).max() { return storm }
        if let precip = codes.filter({ (51...86).contains($0) }).max() { return precip }
        var freq: [Int: Int] = [:]
        for code in codes { freq[code, default: 0] += 1 }
        return freq.max { lhs, rhs in
            if lhs.value != rhs.value { return lhs.value < rhs.value }
            return lhs.key < rhs.key
        }?.key
    }
}

private extension Confidence {
    var rawValueString: String {
        switch self {
        case .high: return "high"
        case .medium: return "medium"
        case .low: return "low"
        }
    }
}
