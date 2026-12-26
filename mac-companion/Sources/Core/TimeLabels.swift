// SPDX-License-Identifier: LGPL-3.0-only
import Foundation

/// User clock format preference matching Android's `ClockFormat`.
enum ClockFormat: String, CaseIterable, Codable, Sendable {
    case system
    case h12
    case h24

    var title: String {
        switch self {
        case .system: return "System"
        case .h12: return "12-hour"
        case .h24: return "24-hour"
        }
    }

    func resolved24Hours(locale: Locale = .current) -> Bool {
        switch self {
        case .system: return TimeLabels.prefers24Hours(locale)
        case .h12: return false
        case .h24: return true
        }
    }
}

/// Hours and days as they are written in the popover, in the local time of the city.
struct TimeLabels: Equatable, Sendable {
    let uses24Hours: Bool
    private let calendar: Calendar

    private static let cacheLock = NSLock()
    private static var prefers24HourCache: [String: Bool] = [:]

    /// - Parameter uses24Hours: nil follows the region and the settings of the Mac.
    init(timeZone: TimeZone, locale: Locale = .current, uses24Hours: Bool? = nil) {
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = timeZone
        calendar.locale = locale
        self.calendar = calendar
        self.uses24Hours = uses24Hours ?? Self.prefers24Hours(locale)
    }

    init(timeZone: TimeZone, clockFormat: ClockFormat, locale: Locale = .current) {
        self.init(timeZone: timeZone, locale: locale, uses24Hours: clockFormat.resolved24Hours(locale: locale))
    }

    static func invalidateLocaleCache() {
        cacheLock.lock()
        prefers24HourCache.removeAll()
        cacheLock.unlock()
    }

    static func prefers24Hours(_ locale: Locale) -> Bool {
        let key = locale.identifier
        cacheLock.lock()
        if let cached = prefers24HourCache[key] {
            cacheLock.unlock()
            return cached
        }
        cacheLock.unlock()

        let format = DateFormatter.dateFormat(fromTemplate: "j", options: 0, locale: locale) ?? "HH"
        let result = !format.contains("a")

        cacheLock.lock()
        if prefers24HourCache.count >= 16 { prefers24HourCache.removeAll() }
        prefers24HourCache[key] = result
        cacheLock.unlock()
        return result
    }

    /// Formats an integer clock hour (`0...23`) as `"22:00"` (24h) or `"10 PM"` (12h).
    static func clockHourLabel(_ hour: Int, uses24Hours: Bool) -> String {
        let normalized = ((hour % 24) + 24) % 24
        if uses24Hours { return String(format: "%02d:00", normalized) }
        let twelveHour = normalized % 12 == 0 ? 12 : normalized % 12
        let suffix = normalized < 12 ? "AM" : "PM"
        return "\(twelveHour) \(suffix)"
    }

    func hourOfDay(_ date: Date) -> Int {
        calendar.component(.hour, from: date)
    }

    func isSameDay(_ first: Date, _ second: Date) -> Bool {
        calendar.isDate(first, inSameDayAs: second)
    }

    /// "15" or "3p": narrow enough for a column of the matrix.
    func hour(_ date: Date) -> String {
        let hour = hourOfDay(date)
        if uses24Hours { return String(format: "%02d", hour) }
        return "\(hour % 12 == 0 ? 12 : hour % 12)\(hour < 12 ? "a" : "p")"
    }

    /// "15:00" or "3 PM"
    func time(_ date: Date) -> String {
        let parts = calendar.dateComponents([.hour, .minute], from: date)
        let hour = parts.hour ?? 0
        let minute = parts.minute ?? 0
        if uses24Hours { return String(format: "%02d:%02d", hour, minute) }
        let twelveHour = hour % 12 == 0 ? 12 : hour % 12
        let suffix = hour < 12 ? "AM" : "PM"
        return minute == 0 ? "\(twelveHour) \(suffix)" : String(format: "%d:%02d ", twelveHour, minute) + suffix
    }

    /// "Wed"
    func weekday(_ date: Date) -> String {
        calendar.shortWeekdaySymbols[calendar.component(.weekday, from: date) - 1]
    }

    /// "Wed 15:00"
    func dayTime(_ date: Date) -> String {
        "\(weekday(date)) \(time(date))"
    }

    /// "Wed 10:00–16:00" or "Tue 20:00–00:00" when ending on the same local day (including midnight ending that day).
    /// Includes the ending weekday when crossing past midnight into another day (e.g. "Wed 22:00 – Thu 02:00").
    func range(from start: Date, to end: Date) -> String {
        let sameCalendarDay = isSameDay(start, end)
        let endsAtNextMidnight: Bool = {
            // Allow up to 26 hours so 25-hour DST fall-back days ending at local 00:00 stay single-day.
            guard end > start, end.timeIntervalSince(start) <= 26 * secondsPerHour else { return false }
            let parts = calendar.dateComponents([.hour, .minute, .second], from: end)
            guard (parts.hour ?? -1) == 0, (parts.minute ?? -1) == 0, (parts.second ?? -1) == 0 else { return false }
            return isSameDay(start, end.addingTimeInterval(-1))
        }()
        if sameCalendarDay || endsAtNextMidnight {
            return "\(dayTime(start))–\(time(end))"
        }
        return "\(dayTime(start)) – \(dayTime(end))"
    }
}
