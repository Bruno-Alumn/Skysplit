// SPDX-License-Identifier: LGPL-3.0-only
import Foundation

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
            guard end > start, end.timeIntervalSince(start) <= 24 * secondsPerHour else { return false }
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
