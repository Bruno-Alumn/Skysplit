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
    case space
}

enum PopoverCommand: Equatable, Sendable {
    case refresh
    case select(PopoverTab)
    /// One hour of the chart, or one image of the radar, backwards or forwards.
    case step(Int)
    /// Plays or pauses the radar.
    case togglePlayback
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
            return key == .character("r") ? .refresh : nil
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
}
