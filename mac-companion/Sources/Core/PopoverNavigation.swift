// SPDX-License-Identifier: LGPL-3.0-only
import Foundation

/// What the popover can show under its header.
enum PopoverTab: String, CaseIterable, Codable, Sendable {
    case models
    case radar
    case accuracy

    var title: String {
        switch self {
        case .models: return "Models"
        case .radar: return "Radar"
        case .accuracy: return "Accuracy"
        }
    }

    /// The key that selects it: 1, 2 or 3.
    var key: String {
        String((Self.allCases.firstIndex(of: self) ?? 0) + 1)
    }
}

/// A key pressed while the popover is open.
enum ShortcutKey: Equatable, Sendable {
    case character(String)
    case leftArrow
    case rightArrow
    case upArrow
    case downArrow
    case returnKey
    case escape
    case space
}

enum PopoverCommand: Equatable, Sendable {
    case refresh
    case select(PopoverTab)
    /// One hour of the chart, or one image of the radar, backwards or forwards.
    case step(Int)
    /// Plays or pauses the radar.
    case togglePlayback
    /// Quick city hotkey (`⌘1`–`⌘9`), 0-based index into saved cities.
    case selectCity(index: Int)
    /// Quick hotkey (`⌘0`) for Current Location.
    case selectCurrentLocation
    /// Steps to previous (`-1`) or next (`+1`) city (`⌘[` / `⌘]`).
    case stepCity(Int)
    /// Opens the city search & glance sheet (`⌘K` / `⌘F`).
    case openCitySearch
    /// Opens the Tailscale Sync & Settings window (`⌘,`).
    case openSync
    /// Copies the minimalist PNG forecast card to the clipboard (`⌘C`).
    case copyForecastCard
}

/// Keyboard commands handled while `CitySearchView` is active.
enum CitySearchCommand: Equatable, Sendable {
    case move(Int)
    case confirm
    case dismiss
    case selectCity(index: Int)
    case selectCurrentLocation
}

enum PopoverShortcuts {
    /// - Parameters:
    ///   - isCommandDown: ⌘ is held, and nothing else.
    ///   - hasOtherModifiers: ⌥, ⌃ or ⇧ is held: these keys are left to the system.
    ///   - hasFocusedControl: a button or interactive control currently holds keyboard focus (Space activates it).
    ///   - hasFocusedPlot: a focusable chart/scrubber currently holds keyboard focus (Left/Right route to its `.onMoveCommand`).
    ///   - plotHandlesSpace: true on macOS 14+ where `FrameScrubber` handles Space via `.onKeyPress(.space)`.
    /// - Returns: nil when the key means nothing here, and must be left to whatever has the focus.
    static func command(
        for key: ShortcutKey,
        tab: PopoverTab,
        isCommandDown: Bool = false,
        hasOtherModifiers: Bool = false,
        hasFocusedControl: Bool = false,
        hasFocusedPlot: Bool = false,
        plotHandlesSpace: Bool = true
    ) -> PopoverCommand? {
        if hasOtherModifiers { return nil }
        if isCommandDown {
            guard case let .character(character) = key else { return nil }
            switch character {
            case "r": return .refresh
            case "c": return .copyForecastCard
            case "k", "f": return .openCitySearch
            case ",": return .openSync
            case "[": return .stepCity(-1)
            case "]": return .stepCity(1)
            case "0": return .selectCurrentLocation
            case "1", "2", "3", "4", "5", "6", "7", "8", "9":
                if let digit = Int(character) { return .selectCity(index: digit - 1) }
                return nil
            default: return nil
            }
        }
        switch key {
        case let .character(character):
            if character == "[" { return .stepCity(-1) }
            if character == "]" { return .stepCity(1) }
            return PopoverTab.allCases.first { $0.key == character }.map(PopoverCommand.select)
        case .leftArrow:
            if hasFocusedPlot { return nil }
            return tab == .accuracy ? nil : .step(-1)
        case .rightArrow:
            if hasFocusedPlot { return nil }
            return tab == .accuracy ? nil : .step(1)
        case .space:
            guard tab == .radar else { return nil }
            if hasFocusedControl || (hasFocusedPlot && plotHandlesSpace) { return nil }
            return .togglePlayback
        case .upArrow, .downArrow, .returnKey, .escape:
            return nil
        }
    }

    /// Keyboard navigation inside `CitySearchView` (`↑`/`↓`, `Return`, `Escape`, and `⌘0`–`⌘9`).
    static func searchCommand(
        for key: ShortcutKey,
        isCommandDown: Bool = false,
        hasOtherModifiers: Bool = false
    ) -> CitySearchCommand? {
        if hasOtherModifiers { return nil }
        if isCommandDown {
            guard case let .character(character) = key else { return nil }
            switch character {
            case "0": return .selectCurrentLocation
            case "1", "2", "3", "4", "5", "6", "7", "8", "9":
                if let digit = Int(character) { return .selectCity(index: digit - 1) }
                return nil
            default: return nil
            }
        }
        switch key {
        case .upArrow: return .move(-1)
        case .downArrow: return .move(1)
        case .returnKey: return .confirm
        case .escape: return .dismiss
        default: return nil
        }
    }

    /// Where the arrow keys take the selection of the chart, or of the images of the radar.
    ///
    /// - Parameters:
    ///   - current: nil when nothing is selected: the first arrow then selects the first one.
    ///   - count: number of hours or images.
    /// - Returns: nil when there is nothing to select.
    static func step(from current: Int?, by delta: Int, count: Int) -> Int? {
        guard count > 0 else { return nil }
        guard let current else { return 0 }
        return min(max(current + delta, 0), count - 1)
    }

    /// Moves a list highlight index by `delta` (`-1` or `+1`), clamping to `0..<count`.
    static func moveSelection(from current: Int?, by delta: Int, count: Int) -> Int? {
        guard count > 0 else { return nil }
        guard let current else { return delta >= 0 ? 0 : count - 1 }
        return min(max(current + delta, 0), count - 1)
    }
}

/// Monotonic search-generation guard ensuring slow earlier geocoding responses never overwrite newer queries.
struct SearchGenerationTracker: Equatable, Sendable {
    private(set) var current: UInt64 = 0

    @discardableResult
    mutating func begin() -> UInt64 {
        current &+= 1
        return current
    }

    func isCurrent(_ generation: UInt64) -> Bool {
        generation == current
    }
}

/// VoiceOver description builders for the menu-bar status item and key controls.
enum AccessibilityFormatting {
    static func statusBarDescription(
        cityName: String?,
        summary: ConsensusSummary?,
        formatter: UnitFormatter
    ) -> String {
        guard let cleanCity = ConsensusSummary.sanitizedDisplayCityName(cityName) else {
            return "Skysplit weather, no city selected"
        }
        guard let summary, let temp = summary.temperature, temp.median.isFinite else {
            return "Skysplit weather for \(cleanCity)"
        }
        var parts = ["Skysplit, \(cleanCity), \(formatter.temperature(temp.median)) \(formatter.temperature.spokenName)"]
        if summary.isRainExpected, let outlook = summary.rainOutlook, outlook.totalModels > 0 {
            let rainy = min(max(outlook.rainyModels, 0), outlook.totalModels)
            parts.append(UnitFormatter.modelsSeeRain(rainy, of: outlook.totalModels))
        } else if let confidence = summary.confidence {
            if temp.count >= 2 && temp.spread.isFinite {
                parts.append("\(formatter.halfSpread(temp)), \(confidence.label) agreement")
            } else {
                parts.append("\(confidence.label) agreement")
            }
        }
        return parts.joined(separator: ", ")
    }

    /// Natural spoken phrasing for the Hero rain outlook pill (avoids raw `"4/6"`, `"12 h"`).
    static func rainBadgeLabel(
        outlook: RainAgreement,
        isRainExpected: Bool,
        rainStart: Date?,
        now: Date?,
        timeLabels: TimeLabels,
        hours: Int = ConsensusSummary.rainOutlookHours
    ) -> String {
        if !isRainExpected {
            let dry = outlook.totalModels - outlook.rainyModels
            if outlook.totalModels == 1 {
                return "1 model dry for \(hours) hours"
            }
            return "\(dry) of \(outlook.totalModels) models dry for \(hours) hours"
        }
        let lead = UnitFormatter.modelsSeeRain(outlook.rainyModels, of: outlook.totalModels)
        guard let rainStart, let now else { return lead }
        if rainStart <= now {
            return "\(lead) now"
        }
        return "\(lead) starting at \(timeLabels.time(rainStart))"
    }

    /// Natural spoken phrasing for an insight pill (expands `"·"`, `"vs"`, and `"48 h"` / `"h"`).
    static func insightPillLabel(title: String, value: String, detail: String) -> String {
        func clean(_ raw: String) -> String {
            var s = raw
                .replacingOccurrences(of: "\u{00A0}", with: " ")
                .replacingOccurrences(of: " · ", with: ", ")
                .replacingOccurrences(of: "·", with: ", ")
                .replacingOccurrences(of: " vs ", with: " versus ")
                .replacingOccurrences(of: "48 h", with: "48 hours")
                .replacingOccurrences(of: "2 h", with: "2 hours")
            while let range = s.range(of: #"(\d+)\s+h\b"#, options: .regularExpression) {
                let match = String(s[range])
                let digits = match.prefix { $0.isNumber }
                let unit = digits == "1" ? "hour" : "hours"
                s.replaceSubrange(range, with: "\(digits) \(unit)")
            }
            return s
        }
        return "\(title): \(clean(value)), \(clean(detail))"
    }

    /// Natural spoken phrasing for the dew point & relative humidity atmosphere cell.
    static func dewPointLabel(dewPoint: Double?, humidity: Double?, formatter: UnitFormatter) -> String {
        let value = dewPoint.map { "\(formatter.temperature($0)) \(formatter.temperature.spokenName)" } ?? "unavailable"
        var parts = ["Dew point \(value)"]
        if let dewPoint {
            parts.append(UnitFormatter.dewPointComfort(dewPoint))
        }
        if let humidity, humidity.isFinite {
            parts.append("\(Int(humidity.rounded())) percent relative humidity")
        }
        return parts.joined(separator: ", ")
    }

    /// Natural spoken phrasing for the sea-level barometric pressure atmosphere cell.
    static func pressureLabel(
        pressure: Double?,
        trend: PressureTrend?,
        hasRapidDrop: Bool,
        formatter: UnitFormatter
    ) -> String {
        let value = pressure.map { "\(formatter.pressure($0, includeUnit: false)) \(formatter.pressure.spokenName)" } ?? "unavailable"
        var parts = ["Sea-level pressure \(value)"]
        if let trend {
            let delta = formatter.pressureDelta(trend.deltaHpa, includeUnit: false)
            parts.append("\(trend.direction.label), \(delta) \(formatter.pressure.spokenName) over 3 hours")
        }
        if hasRapidDrop {
            parts.append("Rapid pressure drop storm front detected")
        }
        return parts.joined(separator: ", ")
    }

    /// Natural spoken phrasing for the UV index atmosphere cell (avoids `"Est."`, `"·"`).
    static func uvLabel(
        uv: Double,
        peakUV: Double?,
        peakUVTime: String?,
        isEstimated: Bool
    ) -> String {
        var parts = ["UV index \(UnitFormatter.uvValue(uv)), \(UnitFormatter.uvCategory(uv))"]
        if let peakUV, peakUV >= 0.5 {
            if let peakUVTime {
                parts.append("peak \(UnitFormatter.uvValue(peakUV)) around \(peakUVTime)")
            } else {
                parts.append("peak \(UnitFormatter.uvValue(peakUV))")
            }
        }
        if isEstimated {
            parts.append("estimated from solar elevation and cloud cover")
        }
        return parts.joined(separator: ", ")
    }
}
