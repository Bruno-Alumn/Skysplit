// SPDX-License-Identifier: LGPL-3.0-only
import Foundation

/// Host allowlist policy enforced on initial requests and every HTTP redirect hop.
enum NetworkRedirectPolicy: Equatable, Sendable {
    /// AEMET OpenData API endpoints (`horaria`, `maestro`, `datos`): strictly `opendata.aemet.es`.
    case openDataAEMET
    /// AEMET public web geolocation endpoint: `www.aemet.es` / `aemet.es`.
    case aemetWeb
    /// Forecast, air quality, geocoding, and official severe-weather APIs.
    case forecastProviders
    /// RainViewer timeline & radar tiles + OpenStreetMap base tiles.
    case radar
    /// GitHub Releases API & release-asset CDN downloads.
    case githubUpdates
    /// External browser release page links.
    case githubReleasePage
}

/// HTTPS enforcement, strict host allowlists, bounded redirect validation, and secret/URL redaction.
/// Parity-aligned with Android Pass 5 network security hardening.
enum NetworkSecurity {
    static let defaultMaxRedirects = 5

    private static let sensitiveHeaderNames: Set<String> = [
        "api_key",
        "x-api-key",
        "authorization",
        "proxy-authorization",
        "cookie",
    ]

    private static let githubPresignedQueryKeyNames: Set<String> = [
        "sig",
        "signature",
        "x-amz-signature",
        "x-amz-credential",
        "x-amz-security-token",
        "token",
    ]

    private static let sensitiveQueryKeyNames: Set<String> = [
        "api_key",
        "apikey",
        "key",
        "token",
        "access_token",
        "auth",
        "passphrase",
        "secret",
        "password",
        "sig",
        "signature",
        "x-amz-signature",
        "x-amz-credential",
        "x-amz-security-token",
    ]

    private static let openDataAEMETHosts: Set<String> = [
        "opendata.aemet.es",
    ]

    private static let aemetWebHosts: Set<String> = [
        "www.aemet.es",
        "aemet.es",
    ]

    private static let forecastProviderHosts: Set<String> = [
        "api.open-meteo.com",
        "air-quality-api.open-meteo.com",
        "geocoding-api.open-meteo.com",
        "api.met.no",
        "api.weather.gov",
        "api.brightsky.dev",
        "www.aemet.es",
        "aemet.es",
        "opendata.aemet.es",
    ]

    private static let radarExactHosts: Set<String> = [
        "api.rainviewer.com",
        "tilecache.rainviewer.com",
        "tile.openstreetmap.org",
        "a.tile.openstreetmap.org",
        "b.tile.openstreetmap.org",
        "c.tile.openstreetmap.org",
    ]

    private static let githubUpdateHosts: Set<String> = [
        "api.github.com",
        "github.com",
        "objects.githubusercontent.com",
        "release-assets.githubusercontent.com",
        "github-releases.githubusercontent.com",
        "uploads.github.com",
        "codeload.github.com",
    ]

    private static let githubReleasePageHosts: Set<String> = [
        "github.com",
    ]

    /// Enforces HTTPS-only, no URL userinfo, standard port (443 or omitted), and exact host allowlist.
    static func isAllowedURL(_ url: URL, policy: NetworkRedirectPolicy) -> Bool {
        guard url.scheme?.lowercased() == "https",
              url.user == nil,
              url.password == nil,
              let rawHost = url.host?.trimmingCharacters(in: .whitespacesAndNewlines),
              !rawHost.isEmpty
        else {
            return false
        }
        if let port = url.port, port != 443 {
            return false
        }
        let host = rawHost.lowercased()
        guard !host.hasSuffix("."), !host.contains("..") else { return false }

        switch policy {
        case .openDataAEMET:
            return openDataAEMETHosts.contains(host)
        case .aemetWeb:
            return aemetWebHosts.contains(host)
        case .forecastProviders:
            return forecastProviderHosts.contains(host)
        case .radar:
            if radarExactHosts.contains(host) { return true }
            return host.hasSuffix(".rainviewer.com") && host.count > ".rainviewer.com".count
        case .githubUpdates:
            return githubUpdateHosts.contains(host)
        case .githubReleasePage:
            return githubReleasePageHosts.contains(host)
        }
    }

    /// Validates an HTTP redirect target against `policy` and `maxHops`, and strips ALL sensitive headers
    /// (`api_key`, `Authorization`, `Cookie`, etc.) from every redirect hop.
    /// Returns `nil` to block the redirect cleanly.
    static func validatedRedirectRequest(
        from originalRequest: URLRequest?,
        to proposedRequest: URLRequest,
        hopCount: Int,
        policy: NetworkRedirectPolicy,
        maxHops: Int = defaultMaxRedirects
    ) -> URLRequest? {
        guard hopCount >= 0, hopCount < maxHops else { return nil }
        guard let targetURL = proposedRequest.url, isAllowedURL(targetURL, policy: policy) else {
            return nil
        }
        if let origURL = originalRequest?.url,
           origURL.host?.lowercased() != targetURL.host?.lowercased(),
           crossHostRedirectLeaksSensitiveQuery(from: origURL, to: targetURL, policy: policy) {
            return nil
        }
        var sanitized = proposedRequest
        if let headers = sanitized.allHTTPHeaderFields {
            for headerName in headers.keys where sensitiveHeaderNames.contains(headerName.lowercased()) {
                sanitized.setValue(nil, forHTTPHeaderField: headerName)
            }
        }
        return sanitized
    }

    private static func crossHostRedirectLeaksSensitiveQuery(
        from origURL: URL,
        to targetURL: URL,
        policy: NetworkRedirectPolicy
    ) -> Bool {
        guard let targetItems = URLComponents(url: targetURL, resolvingAgainstBaseURL: false)?.queryItems else {
            return false
        }
        let origKeys = Set(
            (URLComponents(url: origURL, resolvingAgainstBaseURL: false)?.queryItems ?? [])
                .compactMap { item -> String? in
                    guard !(item.value ?? "").isEmpty else { return nil }
                    return item.name.lowercased()
                }
        )
        return targetItems.contains { item in
            guard !(item.value ?? "").isEmpty else { return false }
            let key = item.name.lowercased()
            guard sensitiveQueryKeyNames.contains(key) else { return false }
            // Allow server-issued presigned CDN URLs (Azure SAS `sig` / AWS S3 `X-Amz-*` / `token`)
            // on allowlisted GitHub update hosts unless the key was already present in the original request.
            if policy == .githubUpdates, githubPresignedQueryKeyNames.contains(key) {
                return origKeys.contains(key)
            }
            return true
        }
    }

    // MARK: - Secret & URL redaction

    private static let jwtRegex = try! NSRegularExpression(
        pattern: #"\beyJ[A-Za-z0-9_-]{8,}\.[A-Za-z0-9_-]{8,}\.[A-Za-z0-9_-]{8,}\b"#,
        options: []
    )
    private static let bearerRegex = try! NSRegularExpression(
        pattern: #"(?i)\b(Bearer|Basic)\s+[A-Za-z0-9._~+/=-]{6,}"#,
        options: []
    )
    private static let querySecretRegex = try! NSRegularExpression(
        pattern: #"(?i)([?&](?:api_key|apikey|key|token|access_token|auth|passphrase|secret|password|sig|signature|x-amz-signature|x-amz-credential|x-amz-security-token)=)([^&\s'"<>#]+)"#,
        options: []
    )
    private static let keyValueSecretRegex = try! NSRegularExpression(
        pattern: #"(?i)\b(api_key|x-api-key|apikey|passphrase|authorization|access_token|secret)\s*([:=])\s*([^\s,;'"<>]+)"#,
        options: []
    )
    private static let urlWithQueryRegex = try! NSRegularExpression(
        pattern: #"https?://[^\s'"<>?#]+\?[^\s'"<>#]+"#,
        options: []
    )

    /// Returns `"scheme://host/path"` with userinfo and query parameters stripped so URLs in logs/errors
    /// never expose coordinates, query tokens, or credentials.
    static func redactedURL(_ url: URL) -> String {
        guard var components = URLComponents(url: url, resolvingAgainstBaseURL: false) else {
            return "<redacted-url>"
        }
        components.user = nil
        components.password = nil
        components.query = nil
        components.fragment = nil
        return components.string ?? "<redacted-url>"
    }

    /// Scrubs raw URL query strings, known runtime secrets, JWTs (AEMET OpenData keys), Bearer tokens,
    /// and sensitive key/value pairs from any error message, diagnostic string, or log text.
    static func redactSecrets(_ text: String, knownSecrets: [String] = []) -> String {
        guard !text.isEmpty else { return text }
        var output = text

        // Strip query strings from embedded http(s) URLs FIRST so `<redacted>` placeholders
        // inserted later cannot prematurely terminate URL query matching.
        let initialRange = NSRange(output.startIndex..<output.endIndex, in: output)
        let matches = urlWithQueryRegex.matches(in: output, options: [], range: initialRange)
        for match in matches.reversed() {
            guard let range = Range(match.range, in: output),
                  let parsed = URL(string: String(output[range])) else { continue }
            output.replaceSubrange(range, with: redactedURL(parsed) + "?<redacted>")
        }

        for rawSecret in knownSecrets {
            let trimmed = rawSecret.trimmingCharacters(in: .whitespacesAndNewlines)
            guard trimmed.count >= 4 else { continue }
            output = output.replacingOccurrences(of: trimmed, with: "<redacted>")
            if let encoded = trimmed.addingPercentEncoding(withAllowedCharacters: .urlQueryAllowed),
               encoded != trimmed {
                output = output.replacingOccurrences(of: encoded, with: "<redacted>")
            }
        }

        output = replacingMatches(jwtRegex, in: output, withTemplate: "<redacted-token>")
        output = replacingMatches(bearerRegex, in: output, withTemplate: "$1 <redacted>")
        output = replacingMatches(querySecretRegex, in: output, withTemplate: "$1<redacted>")
        output = replacingMatches(keyValueSecretRegex, in: output, withTemplate: "$1$2<redacted>")
        return output
    }

    private static func replacingMatches(
        _ regex: NSRegularExpression,
        in text: String,
        withTemplate template: String
    ) -> String {
        let range = NSRange(text.startIndex..<text.endIndex, in: text)
        return regex.stringByReplacingMatches(in: text, options: [], range: range, withTemplate: template)
    }

    /// Strips a leading UTF-8 BOM (`0xEF 0xBB 0xBF`) if present so `JSONDecoder` never fails on BOM-prefixed responses.
    static func stripUTF8BOM(_ data: Data) -> Data {
        if data.count >= 3,
           data[data.startIndex] == 0xEF,
           data[data.index(data.startIndex, offsetBy: 1)] == 0xBB,
           data[data.index(data.startIndex, offsetBy: 2)] == 0xBF {
            return Data(data.dropFirst(3))
        }
        return data
    }

    // MARK: - Captive-portal HTML-200 & raster magic-byte validation

    /// Supported raster tile formats validated strictly by file magic bytes.
    enum RasterImageFormat: String, Equatable, Sendable {
        case png
        case jpeg
        case webp
    }

    private static let pngSignature: [UInt8] = [0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A]
    private static let jpegSignature: [UInt8] = [0xFF, 0xD8, 0xFF]
    private static let riffSignature: [UInt8] = [0x52, 0x49, 0x46, 0x46]
    private static let webpSignature: [UInt8] = [0x57, 0x45, 0x42, 0x50]

    /// Detects PNG (8-byte signature), JPEG (`FF D8 FF`), or WebP (`RIFF....WEBP`, >= 12 bytes)
    /// directly from raw bytes before image decoding or disk caching.
    static func detectRasterImageFormat(_ data: Data) -> RasterImageFormat? {
        guard data.count >= 3 else { return nil }
        let headerCount = min(data.count, 12)
        var header = [UInt8](repeating: 0, count: headerCount)
        data.copyBytes(to: &header, count: headerCount)

        if headerCount >= 8 && header[0..<8].elementsEqual(pngSignature) {
            return .png
        }
        if header[0..<3].elementsEqual(jpegSignature) {
            return .jpeg
        }
        if headerCount >= 12 && header[0..<4].elementsEqual(riffSignature) && header[8..<12].elementsEqual(webpSignature) {
            return .webp
        }
        return nil
    }

    /// True iff `data` begins with valid PNG, JPEG, or WebP magic bytes.
    static func isValidRasterImage(_ data: Data) -> Bool {
        detectRasterImageFormat(data) != nil
    }

    /// Detects captive-portal or proxy `HTTP 200 OK` HTML/XHTML interceptions from either the HTTP
    /// `Content-Type` header (`text/html`, `application/xhtml+xml`) or the leading payload bytes
    /// (after stripping optional UTF-8 BOM and leading ASCII whitespace).
    /// Parity-aligned with Android `NetworkSecurity.isCaptivePortalHtml`.
    static func isCaptivePortalHTML(contentType: String?, data: Data) -> Bool {
        if let rawType = contentType {
            let mediaType = rawType
                .split(separator: ";", maxSplits: 1, omittingEmptySubsequences: false)
                .first?
                .trimmingCharacters(in: .whitespacesAndNewlines)
                .lowercased() ?? ""
            if mediaType == "text/html" || mediaType == "application/xhtml+xml" {
                return true
            }
        }

        let clean = stripUTF8BOM(data)
        guard !clean.isEmpty else { return false }

        // Skip leading ASCII whitespace (` `, `\t`, `\r`, `\n`) without allocating the full payload.
        var idx = clean.startIndex
        let scanLimit = clean.index(clean.startIndex, offsetBy: min(clean.count, 512))
        while idx < scanLimit {
            let b = clean[idx]
            if b == 0x20 || b == 0x09 || b == 0x0A || b == 0x0D {
                idx = clean.index(after: idx)
            } else {
                break
            }
        }
        guard idx < scanLimit else { return false }

        let endIdx = clean.index(idx, offsetBy: min(clean.distance(from: idx, to: clean.endIndex), 512))
        let prefix = String(decoding: clean[idx..<endIdx], as: UTF8.self).lowercased()

        if prefix.hasPrefix("<!doctype html")
            || prefix.hasPrefix("<html")
            || prefix.hasPrefix("<head")
            || prefix.hasPrefix("<body")
            || prefix.hasPrefix("<script") {
            return true
        }
        if prefix.hasPrefix("<!--") && (prefix.contains("<html") || prefix.contains("<!doctype")) {
            return true
        }
        return false
    }
}

/// Decodes an individual JSON array element lossily so a single `null` or corrupt object never fails the whole array.
struct LossyElement<T: Decodable>: Decodable {
    let value: T?

    init(from decoder: Decoder) throws {
        let container = try decoder.singleValueContainer()
        if container.decodeNil() {
            value = nil
        } else {
            value = try? container.decode(T.self)
        }
    }
}

/// Decodes a JSON array lossily, skipping `null` or malformed items while preserving every valid element.
struct LossyArray<T: Decodable>: Decodable {
    let elements: [T]

    init(from decoder: Decoder) throws {
        var container = try decoder.unkeyedContainer()
        var items: [T] = []
        while !container.isAtEnd {
            if let wrapped = try? container.decode(LossyElement<T>.self) {
                if let val = wrapped.value {
                    items.append(val)
                }
            } else {
                _ = try? container.decode(EmptyJSONDiscard.self)
            }
        }
        elements = items
    }
}

private struct EmptyJSONDiscard: Decodable {}

/// Lossy numeric decoder accepting JSON numbers (`Double`, `Int`) and numeric strings (`"12.5"`, `"12,5"`),
/// returning `nil` for `null`, non-numeric strings, or non-finite values instead of failing the parent object.
struct LossyDouble: Decodable {
    let value: Double?

    init(from decoder: Decoder) throws {
        let container = try decoder.singleValueContainer()
        if container.decodeNil() {
            value = nil
        } else if let num = try? container.decode(Double.self), num.isFinite {
            value = num
        } else if let str = try? container.decode(String.self) {
            let trimmed = str.replacingOccurrences(of: ",", with: ".").trimmingCharacters(in: .whitespacesAndNewlines)
            if let num = Double(trimmed), num.isFinite {
                value = num
            } else {
                value = nil
            }
        } else {
            value = nil
        }
    }
}

/// Lossy integer decoder accepting JSON integers, whole-number floats (`3.0`), and numeric strings (`"61"`, `"200"`).
struct LossyInt: Decodable {
    let value: Int?

    init(from decoder: Decoder) throws {
        let container = try decoder.singleValueContainer()
        if container.decodeNil() {
            value = nil
        } else if let num = try? container.decode(Int.self) {
            value = num
        } else if let dbl = try? container.decode(Double.self),
                  dbl.isFinite,
                  dbl >= Double(Int.min), dbl <= Double(Int.max),
                  abs(dbl - dbl.rounded()) < 1e-6 {
            value = Int(dbl.rounded())
        } else if let str = try? container.decode(String.self) {
            let trimmed = str.trimmingCharacters(in: .whitespacesAndNewlines)
            if let num = Int(trimmed) {
                value = num
            } else if let dbl = Double(trimmed),
                      dbl.isFinite,
                      dbl >= Double(Int.min), dbl <= Double(Int.max),
                      abs(dbl - dbl.rounded()) < 1e-6 {
                value = Int(dbl.rounded())
            } else {
                value = nil
            }
        } else {
            value = nil
        }
    }
}

/// Pure, deterministic offline-to-online recovery state machine shared by `WeatherStore` and `RadarStore`.
/// Gates auto-recovery strictly on genuine offline -> online transitions with trailing-edge debounce
/// and post-recovery cooldown so Wi-Fi/Tailscale interface flaps never trigger refresh storms.
struct NetworkRecoveryTracker: Equatable, Sendable {
    enum Connectivity: Equatable, Sendable {
        case unknown
        case offline
        case online
    }

    enum Action: Equatable, Sendable {
        case none
        case cancelPending
        case scheduleRecovery(delay: TimeInterval)
    }

    let debounceDelay: TimeInterval
    let cooldown: TimeInterval
    private(set) var connectivity: Connectivity = .unknown
    private(set) var hasPendingRecovery = false
    private(set) var lastRecoveryAt: Date?

    init(debounceDelay: TimeInterval = 1.5, cooldown: TimeInterval = 15.0) {
        self.debounceDelay = max(debounceDelay, 0)
        self.cooldown = max(cooldown, 0)
    }

    /// Processes a path reachability update (`isSatisfied`) and returns whether to schedule or cancel recovery.
    mutating func handlePathChange(isSatisfied: Bool, now: Date = Date()) -> Action {
        let previous = connectivity
        if !isSatisfied {
            connectivity = .offline
            if hasPendingRecovery {
                hasPendingRecovery = false
                return .cancelPending
            }
            return .none
        }

        connectivity = .online
        guard previous == .offline else {
            return .none
        }
        if let last = lastRecoveryAt {
            let elapsed = now.timeIntervalSince(last)
            if elapsed >= 0 && elapsed < cooldown {
                return .none
            }
            if elapsed < 0 {
                // Backward system clock jump: reset stale cooldown safely.
                lastRecoveryAt = nil
            }
        }
        hasPendingRecovery = true
        return .scheduleRecovery(delay: debounceDelay)
    }

    /// Evaluates whether the scheduled debounced recovery should actually fire a network refresh now.
    /// Does NOT burn cooldown when `needsRecovery` is false or `isAlreadyRefreshing` is true.
    mutating func consumeScheduledRecovery(
        needsRecovery: Bool,
        isAlreadyRefreshing: Bool,
        now: Date = Date()
    ) -> Bool {
        guard hasPendingRecovery else { return false }
        hasPendingRecovery = false
        guard connectivity == .online, needsRecovery, !isAlreadyRefreshing else { return false }
        if let last = lastRecoveryAt {
            let elapsed = now.timeIntervalSince(last)
            if elapsed >= 0 && elapsed < cooldown {
                return false
            }
        }
        lastRecoveryAt = now
        return true
    }

    mutating func reset() {
        connectivity = .unknown
        hasPendingRecovery = false
        lastRecoveryAt = nil
    }
}

/// `URLSessionTaskDelegate` enforcing HTTPS, bounded hops, host allowlists, and sensitive-header stripping on redirects.
final class SecureRedirectDelegate: NSObject, URLSessionTaskDelegate, @unchecked Sendable {
    let policy: NetworkRedirectPolicy
    let maxHops: Int

    private let lock = NSLock()
    private var hopsByTaskID: [Int: Int] = [:]

    init(policy: NetworkRedirectPolicy, maxHops: Int = NetworkSecurity.defaultMaxRedirects) {
        self.policy = policy
        self.maxHops = maxHops
        super.init()
    }

    func urlSession(
        _ session: URLSession,
        task: URLSessionTask,
        willPerformHTTPRedirection response: HTTPURLResponse,
        newRequest request: URLRequest,
        completionHandler: @escaping (URLRequest?) -> Void
    ) {
        let taskID = task.taskIdentifier
        lock.lock()
        let priorHops = hopsByTaskID[taskID, default: 0]
        hopsByTaskID[taskID] = priorHops + 1
        lock.unlock()

        let validated = NetworkSecurity.validatedRedirectRequest(
            from: task.currentRequest ?? task.originalRequest,
            to: request,
            hopCount: priorHops,
            policy: policy,
            maxHops: maxHops
        )
        completionHandler(validated)
    }

    func urlSession(_ session: URLSession, task: URLSessionTask, didCompleteWithError error: Error?) {
        lock.lock()
        hopsByTaskID.removeValue(forKey: task.taskIdentifier)
        lock.unlock()
    }
}

/// Owns a `URLSession` paired with a `SecureRedirectDelegate` and breaks the session->delegate retain cycle
/// deterministically on `invalidate()` and `deinit`.
final class ManagedURLSession: @unchecked Sendable {
    let session: URLSession
    private let delegate: SecureRedirectDelegate
    private let lock = NSLock()
    private var isInvalidated = false

    init(
        configuration: URLSessionConfiguration,
        policy: NetworkRedirectPolicy,
        maxHops: Int = NetworkSecurity.defaultMaxRedirects
    ) {
        let delegate = SecureRedirectDelegate(policy: policy, maxHops: maxHops)
        self.delegate = delegate
        self.session = URLSession(configuration: configuration, delegate: delegate, delegateQueue: nil)
    }

    func invalidate() {
        lock.lock()
        guard !isInvalidated else {
            lock.unlock()
            return
        }
        isInvalidated = true
        lock.unlock()
        session.invalidateAndCancel()
    }

    deinit {
        invalidate()
    }
}

/// Shared HTTP retry, backoff, and RFC 7231 `Retry-After` parsing utilities.
enum HTTPResilience {
    private static let formatterLock = NSLock()
    private static let httpDateFormatters: [DateFormatter] = {
        let locale = Locale(identifier: "en_US_POSIX")
        let gmt = TimeZone(secondsFromGMT: 0)!
        return [
            "EEE, dd MMM yyyy HH:mm:ss zzz",
            "EEE, d MMM yyyy HH:mm:ss zzz",
            "EEEE, dd-MMM-yy HH:mm:ss zzz",
            "EEE MMM d HH:mm:ss yyyy",
        ].map { format in
            let f = DateFormatter()
            f.locale = locale
            f.timeZone = gmt
            f.dateFormat = format
            return f
        }
    }()

    /// Parses an HTTP `Retry-After` header (non-negative delta-seconds or RFC 7231 HTTP-date:
    /// RFC 1123, RFC 850, ANSI C asctime) and clamps it to `[minSeconds, maxSeconds]`.
    static func parseRetryAfter(
        _ header: String?,
        now: Date = Date(),
        minSeconds: TimeInterval = 15,
        maxSeconds: TimeInterval = 600
    ) -> TimeInterval? {
        guard let trimmed = header?.trimmingCharacters(in: .whitespacesAndNewlines), !trimmed.isEmpty else {
            return nil
        }

        // Delta-seconds: non-negative integer/decimal; overflow of pure digits clamps safely to maxSeconds.
        if let seconds = Double(trimmed) {
            if seconds.isNaN { return nil }
            if seconds.isInfinite {
                return seconds > 0 ? maxSeconds : nil
            }
            guard seconds >= 0 else { return nil }
            return min(max(seconds, minSeconds), maxSeconds)
        }
        if trimmed.allSatisfy({ $0.isASCII && $0.isNumber }) {
            return maxSeconds
        }

        // Normalize runs of whitespace so ANSI C asctime ("Sun Nov  6 08:49:37 1994") parses reliably.
        let collapsed = trimmed.split(whereSeparator: \.isWhitespace).joined(separator: " ")
        formatterLock.lock()
        defer { formatterLock.unlock() }
        for formatter in httpDateFormatters {
            if let date = formatter.date(from: collapsed) {
                let delta = date.timeIntervalSince(now)
                if delta > 0 {
                    return min(max(delta, minSeconds), maxSeconds)
                }
                return minSeconds
            }
        }
        return nil
    }

    /// Computes bounded jittered exponential backoff for transient retry attempt `attempt` (0-indexed).
    /// When `retryAfter` is provided and fits within `maxDelay`, honors it cleanly.
    static func retryDelay(
        attempt: Int,
        retryAfter: TimeInterval? = nil,
        baseDelay: TimeInterval = 0.4,
        maxDelay: TimeInterval = 4.0,
        jitterFraction: Double = 0.25,
        randomUnit: Double? = nil
    ) -> TimeInterval {
        if let retryAfter, retryAfter.isFinite, retryAfter > 0 {
            return min(max(retryAfter, 0.1), maxDelay)
        }
        let expFactor = pow(2.0, Double(min(max(attempt, 0), 8)))
        let raw = min(max(baseDelay * expFactor, 0.05), maxDelay)
        let jitter = min(max(jitterFraction, 0), 0.5)
        let u = min(max(randomUnit ?? Double.random(in: 0...1), 0), 1)
        let multiplier = 1.0 + (u * 2.0 - 1.0) * jitter
        return min(max(raw * multiplier, 0.05), maxDelay)
    }

    /// Only transient server errors (500/502/503/504) are eligible for inline retry; NEVER 4xx or 429.
    static func isRetryableHTTPStatus(_ statusCode: Int) -> Bool {
        statusCode == 500 || statusCode == 502 || statusCode == 503 || statusCode == 504
    }

    /// Only transient mid-flight transport drops / timeouts are eligible for inline retry.
    /// Offline DNS/route errors, TLS errors, redirect rejections, and cancellations are NEVER retried.
    static func isRetryableTransportError(_ error: Error) -> Bool {
        if error is CancellationError { return false }
        guard let urlError = error as? URLError else { return false }
        switch urlError.code {
        case .timedOut, .networkConnectionLost:
            return true
        default:
            return false
        }
    }
}
