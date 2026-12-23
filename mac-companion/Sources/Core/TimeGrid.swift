// SPDX-License-Identifier: LGPL-3.0-only
import Foundation

/// Hours on which all models are aligned. They are always UTC hours, whatever the time zone of the city is.
struct TimeGrid: Equatable, Sendable {
    let start: Date
    let size: Int

    var indices: Range<Int> { 0..<size }

    func time(at index: Int) -> Date {
        start.addingTimeInterval(Double(index) * secondsPerHour)
    }

    /// Starts at the hour that is in progress.
    static func starting(at now: Date, hours: Int) -> TimeGrid {
        let hour = (now.timeIntervalSince1970 / secondsPerHour).rounded(.down)
        return TimeGrid(start: Date(timeIntervalSince1970: hour * secondsPerHour), size: max(0, hours))
    }

    /// Starts at the hour that is in progress, and ends with the local day that is `daysAfterToday` days after today.
    static func starting(at now: Date, daysAfterToday: Int, timeZone: TimeZone) -> TimeGrid {
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = timeZone
        let start = starting(at: now, hours: 0).start
        let today = calendar.startOfDay(for: now)
        guard let end = calendar.date(byAdding: .day, value: daysAfterToday + 1, to: today) else {
            return starting(at: now, hours: 0)
        }
        // Rounded up for time zones that are not aligned with UTC hours.
        let hours = (calendar.startOfDay(for: end).timeIntervalSince(start) / secondsPerHour).rounded(.up)
        return TimeGrid(start: start, size: max(0, Int(hours)))
    }

    /// Groups hours by `stepHours` based on local time, so that 3-hour blocks always start at 0:00, 3:00, 6:00…
    /// The first block is shorter when it has already started.
    func blocks(stepHours: Int, timeZone: TimeZone) -> [Range<Int>] {
        precondition(stepHours > 0, "stepHours must be positive")
        guard size > 0 else { return [] }
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = timeZone

        // When the clock changes, an hour may be skipped or repeated, hence the day in the key.
        func key(_ index: Int) -> [Int] {
            let parts = calendar.dateComponents([.year, .month, .day, .hour], from: time(at: index))
            return [parts.year ?? 0, parts.month ?? 0, parts.day ?? 0, (parts.hour ?? 0) / stepHours]
        }

        var blocks: [Range<Int>] = []
        var blockStart = 0
        var current = key(0)
        for index in 1..<max(size, 1) {
            let next = key(index)
            if stepHours == 1 || next != current {
                blocks.append(blockStart..<index)
                blockStart = index
                current = next
            }
        }
        blocks.append(blockStart..<size)
        return blocks
    }
}
