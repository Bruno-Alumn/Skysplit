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
    /// - Returns: nil when the key means nothing here, and must be left to whatever has the focus.
    static func command(
        for key: ShortcutKey,
        tab: PopoverTab,
        isCommandDown: Bool = false,
        hasOtherModifiers: Bool = false
    ) -> PopoverCommand? {
        if hasOtherModifiers { return nil }
        if isCommandDown {
            guard case let .character(character) = key else { return nil }
            switch character {
            case "r": return .refresh
            case "c": return .copyForecastCard
            case "k", "f": return .openCitySearch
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
            return PopoverTab.allCases.first { $0.key == character }.map(PopoverCommand.select)
        case .leftArrow:
            return tab == .accuracy ? nil : .step(-1)
        case .rightArrow:
            return tab == .accuracy ? nil : .step(1)
        case .space:
            return tab == .radar ? .togglePlayback : nil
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
        guard let cityName, !cityName.isEmpty else { return "Skysplit weather, no city selected" }
        guard let summary, let temp = summary.temperature else { return "Skysplit weather for \(cityName)" }
        var parts = ["Skysplit, \(cityName), \(formatter.temperature(temp.median)) \(formatter.temperature.spokenName)"]
        if summary.isRainExpected, let outlook = summary.rainOutlook {
            parts.append(UnitFormatter.modelsSeeRain(outlook.rainyModels, of: outlook.totalModels))
        } else if let confidence = summary.confidence {
            parts.append("\(formatter.halfSpread(temp)), \(confidence.label) agreement")
        }
        return parts.joined(separator: ", ")
    }
}
