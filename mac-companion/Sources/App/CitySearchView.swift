// SPDX-License-Identifier: LGPL-3.0-only
import SwiftUI

/// Finds a city by name, shows cached multi-city live previews, and supports full keyboard navigation (`↑`/`↓`, `Return`, `⌘0`–`⌘9`).
struct CitySearchView: View {
    @ObservedObject var store: WeatherStore
    @Binding var isPresented: Bool

    private enum Phase: Equatable {
        case idle
        case searching
        case results([City])
        case failed(FetchFailure)
    }

    private enum NavItem: Hashable {
        case currentLocation
        case saved(City)
        case result(City)
    }

    @State private var query: String
    @State private var phase = Phase.idle
    @State private var highlightedIndex: Int?
    @FocusState private var isFocused: Bool
    @Environment(\.colorScheme) private var scheme
    @Environment(\.colorSchemeContrast) private var contrast
    @Environment(\.displayAccessibility) private var displayAccessibility
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    init(store: WeatherStore, isPresented: Binding<Bool>, query: String = "") {
        self.store = store
        _isPresented = isPresented
        _query = State(initialValue: query)
    }

    var body: some View {
        let effectiveContrast = displayAccessibility?.resolvedContrast(contrast) ?? contrast
        VStack(spacing: 0) {
            HStack(spacing: 8) {
                HStack(spacing: 6) {
                    Image(systemName: "magnifyingglass")
                        .font(.system(size: 12, weight: .medium))
                        .foregroundStyle(.secondary)
                    TextField("Search for a city", text: $query)
                        .textFieldStyle(.plain)
                        .font(.system(size: 13.5))
                        .focused($isFocused)
                        .onSubmit(confirmSelection)
                    if phase == .searching {
                        ProgressView().controlSize(.small)
                    } else if !query.isEmpty {
                        Button {
                            query = ""
                            highlightedIndex = nil
                            isFocused = true
                        } label: {
                            Image(systemName: "xmark.circle.fill")
                                .font(.system(size: 12))
                                .foregroundStyle(.secondary)
                        }
                        .buttonStyle(.plain)
                        .help("Clear search")
                        .accessibilityLabel("Clear search")
                    }
                }
                .padding(.horizontal, 9)
                .frame(height: 28)
                .background(
                    RoundedRectangle(cornerRadius: 8, style: .continuous)
                        .fill(Theme.innerWash(scheme))
                )
                .overlay(
                    RoundedRectangle(cornerRadius: 8, style: .continuous)
                        .strokeBorder(
                            Theme.border(scheme, contrast: effectiveContrast),
                            lineWidth: effectiveContrast == .increased ? 1 : 0.5
                        )
                )

                if store.city != nil {
                    Button("Done") { isPresented = false }
                        .controlSize(.small)
                        .keyboardShortcut(.cancelAction)
                }
            }
            .padding(.horizontal, Theme.margin)
            .frame(height: 44)
            Rectangle()
                .fill(Theme.border(scheme, contrast: effectiveContrast))
                .frame(height: effectiveContrast == .increased ? 1 : 0.5)

            ScrollViewReader { proxy in
                ScrollView(.vertical) {
                    VStack(alignment: .leading, spacing: 2) {
                        content
                    }
                    .padding(8)
                }
                .onValueChange(of: highlightedIndex) { newIndex in
                    if let newIndex, navigableItems.indices.contains(newIndex) {
                        if reduceMotion {
                            proxy.scrollTo(navigableItems[newIndex], anchor: .center)
                        } else {
                            withAnimation(.easeOut(duration: 0.12)) {
                                proxy.scrollTo(navigableItems[newIndex], anchor: .center)
                            }
                        }
                    }
                }
            }

            if !store.cities.isEmpty, case .idle = phase {
                Rectangle()
                    .fill(Theme.border(scheme, contrast: effectiveContrast))
                    .frame(height: effectiveContrast == .increased ? 1 : 0.5)
                HStack(spacing: 10) {
                    Text("↑↓ Navigate")
                    Text("↩ Open")
                    Text("⌘1–⌘\(min(store.cities.count, 9)) Quick switch")
                    Spacer(minLength: 0)
                }
                .font(.system(size: 10, weight: .medium))
                .foregroundStyle(.secondary)
                .padding(.horizontal, Theme.margin)
                .frame(height: 26)
            }
        }
        .task(id: query) { await search() }
        .task {
            store.refreshCityGlances()
            // The popover becomes the key window a moment after it shows up.
            try? await Task.sleep(nanoseconds: 150_000_000)
            isFocused = true
        }
        .onReceive(store.searchNavigator.$event) { event in
            guard let event else { return }
            handleNavigation(event.command)
        }
    }

    private var navigableItems: [NavItem] {
        switch phase {
        case let .results(cities):
            return City.disambiguated(cities).map { .result($0.city) }
        case .failed:
            return []
        case .idle, .searching:
            return [.currentLocation] + store.cities.map(NavItem.saved)
        }
    }

    @ViewBuilder
    private var content: some View {
        switch phase {
        case let .results(cities) where cities.isEmpty:
            message("No city matches \"\(trimmedQuery)\".")
        case let .results(cities):
            let items = City.disambiguated(cities)
            ForEach(Array(items.enumerated()), id: \.element.city.id) { index, item in
                CityRow(
                    city: item.city,
                    detail: item.detail,
                    isSelected: false,
                    isHighlighted: highlightedIndex == index,
                    glance: nil,
                    formatter: store.formatter,
                    shortcutHint: nil,
                    onRemove: nil
                ) {
                    pick(item.city)
                }
                .id(NavItem.result(item.city))
            }
        case let .failed(failure):
            message(failure.message)
        case .idle, .searching:
            let located = store.locatedCity ?? (store.city?.isCurrentLocation == true ? store.city : nil)
            let locatedGlance = located.flatMap { store.cityGlances[$0.id] }
            CurrentLocationRow(
                locatedCity: located,
                isSelected: store.city?.isCurrentLocation == true,
                isHighlighted: highlightedIndex == 0,
                glance: locatedGlance,
                formatter: store.formatter,
                shortcutHint: "⌘0"
            ) {
                store.useCurrentLocation()
                isPresented = false
            }
            .id(NavItem.currentLocation)

            if store.cities.isEmpty {
                message("Skysplit compares six weather models for one place.\nSearch for your city to start.")
            } else {
                Text("Saved cities")
                    .textCase(.uppercase)
                    .font(.system(size: 10, weight: .semibold))
                    .tracking(0.6)
                    .foregroundStyle(.secondary)
                    .padding(.horizontal, 8)
                    .padding(.top, 8)
                    .padding(.bottom, 4)
                ForEach(Array(store.cities.enumerated()), id: \.element.id) { index, city in
                    let isSelected = city.id == store.city?.id && store.city?.isCurrentLocation != true
                    CityRow(
                        city: city,
                        detail: city.subtitle,
                        isSelected: isSelected,
                        isHighlighted: highlightedIndex == index + 1,
                        glance: store.cityGlances[city.id],
                        formatter: store.formatter,
                        shortcutHint: index < 9 ? "⌘\(index + 1)" : nil,
                        onRemove: store.cities.count > 1 ? { store.remove(city) } : nil
                    ) {
                        pick(city)
                    }
                    .id(NavItem.saved(city))
                }
            }
        }
    }

    private func handleNavigation(_ command: CitySearchCommand) {
        switch command {
        case let .move(delta):
            highlightedIndex = PopoverShortcuts.moveSelection(
                from: highlightedIndex,
                by: delta,
                count: navigableItems.count
            )
        case .confirm:
            confirmSelection()
        case .dismiss, .selectCity, .selectCurrentLocation:
            break
        }
    }

    private func confirmSelection() {
        let items = navigableItems
        if let idx = highlightedIndex, items.indices.contains(idx) {
            activate(items[idx])
            return
        }
        if case let .results(cities) = phase, let first = City.disambiguated(cities).first?.city {
            pick(first)
        }
    }

    private func activate(_ item: NavItem) {
        switch item {
        case .currentLocation:
            store.useCurrentLocation()
            isPresented = false
        case let .saved(city), let .result(city):
            pick(city)
        }
    }

    private func message(_ text: String) -> some View {
        Text(text)
            .font(.callout)
            .foregroundStyle(.secondary)
            .multilineTextAlignment(.center)
            .frame(maxWidth: .infinity)
            .padding(.vertical, 40)
            .padding(.horizontal, 24)
    }

    private var trimmedQuery: String {
        query.trimmingCharacters(in: .whitespacesAndNewlines)
    }

    private func pick(_ city: City) {
        store.select(city)
        isPresented = false
    }

    /// Runs again each time the text changes, the previous run being cancelled.
    private func search() async {
        highlightedIndex = nil
        let text = trimmedQuery
        // The service only matches names from two letters on.
        guard text.count >= 2 else {
            phase = .idle
            return
        }
        phase = .searching
        // Waits for a pause in typing.
        try? await Task.sleep(nanoseconds: 300_000_000)
        if Task.isCancelled { return }
        let result = await store.searchCities(text)
        if Task.isCancelled { return }
        switch result {
        case let .success(cities): phase = .results(cities)
        case let .failure(failure): phase = .failed(failure)
        }
    }
}

private struct CurrentLocationRow: View {
    let locatedCity: City?
    let isSelected: Bool
    let isHighlighted: Bool
    let glance: CityGlance?
    let formatter: UnitFormatter
    let shortcutHint: String?
    let onPick: () -> Void

    @Environment(\.colorScheme) private var scheme
    @Environment(\.colorSchemeContrast) private var contrast
    @Environment(\.displayAccessibility) private var displayAccessibility
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var isHovered = false

    var body: some View {
        let effectiveContrast = displayAccessibility?.resolvedContrast(contrast) ?? contrast
        Button(action: onPick) {
            HStack(spacing: 8) {
                Image(systemName: isSelected ? "checkmark" : "location.fill")
                    .font(.system(size: 11, weight: .semibold))
                    .foregroundStyle(Theme.accent(scheme))
                    .frame(width: 16)
                VStack(alignment: .leading, spacing: 1) {
                    Text("Current location")
                        .font(.system(size: 13, weight: isSelected ? .semibold : .medium))
                    if let locatedCity, locatedCity.name != City.currentLocationName {
                        let sub = locatedCity.subtitle.isEmpty
                            ? locatedCity.name
                            : "\(locatedCity.name) · \(locatedCity.subtitle)"
                        Text(sub)
                            .font(.system(size: 11))
                            .foregroundStyle(.secondary)
                    }
                }
                .lineLimit(1)
                Spacer(minLength: 6)

                if let glance {
                    CityGlanceBadge(
                        glance: glance,
                        timeZone: locatedCity?.timeZone ?? .current,
                        formatter: formatter
                    )
                }

                if let shortcutHint {
                    ShortcutKeycap(label: shortcutHint, contrast: effectiveContrast)
                }
            }
            .padding(.horizontal, 8)
            .frame(minHeight: 40)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityElement(children: .combine)
        .accessibilityAddTraits(isSelected ? .isSelected : [])
        .background(
            RoundedRectangle(cornerRadius: 8, style: .continuous)
                .fill(rowFill)
        )
        .overlay(
            RoundedRectangle(cornerRadius: 8, style: .continuous)
                .strokeBorder(isHighlighted ? Theme.accent(scheme).opacity(0.55) : Color.clear, lineWidth: 1)
        )
        .onHover { isHovered = $0 }
    }

    private var rowFill: Color {
        if isHighlighted { return Theme.accent(scheme).opacity(scheme == .dark ? 0.16 : 0.10) }
        if isHovered { return Color.primary.opacity(0.07) }
        return Color.clear
    }
}

private struct CityRow: View {
    let city: City
    let detail: String
    let isSelected: Bool
    let isHighlighted: Bool
    let glance: CityGlance?
    let formatter: UnitFormatter
    let shortcutHint: String?
    /// Nil when the city can't be removed.
    let onRemove: (() -> Void)?
    let onPick: () -> Void

    @Environment(\.colorScheme) private var scheme
    @Environment(\.colorSchemeContrast) private var contrast
    @Environment(\.displayAccessibility) private var displayAccessibility
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var isHovered = false

    var body: some View {
        let effectiveContrast = displayAccessibility?.resolvedContrast(contrast) ?? contrast
        HStack(spacing: 8) {
            Button(action: onPick) {
                HStack(spacing: 8) {
                    Image(systemName: isSelected ? "checkmark" : "mappin")
                        .font(.system(size: 11, weight: .semibold))
                        .foregroundStyle(isSelected ? Theme.accent(scheme) : Color.secondary)
                        .frame(width: 16)
                    VStack(alignment: .leading, spacing: 1) {
                        Text(city.name)
                            .font(.system(size: 13, weight: isSelected ? .semibold : .medium))
                        if !detail.isEmpty {
                            Text(detail)
                                .font(.system(size: 11))
                                .foregroundStyle(.secondary)
                        }
                    }
                    .lineLimit(1)
                    Spacer(minLength: 6)

                    if let glance {
                        CityGlanceBadge(
                            glance: glance,
                            timeZone: city.timeZone,
                            formatter: formatter
                        )
                    }
                }
                .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .accessibilityElement(children: .combine)
            .accessibilityAddTraits(isSelected ? .isSelected : [])

            if let onRemove, isHovered {
                Button(action: onRemove) {
                    Image(systemName: "minus.circle.fill")
                        .foregroundStyle(.secondary)
                        .opacity(0.85)
                }
                .buttonStyle(.plain)
                .frame(width: 24)
                .help("Remove \(city.name)")
                .accessibilityLabel("Remove \(city.name)")
            } else if let shortcutHint {
                ShortcutKeycap(label: shortcutHint, contrast: effectiveContrast)
            } else if let onRemove {
                Button(action: onRemove) {
                    Image(systemName: "minus.circle.fill")
                        .foregroundStyle(.secondary)
                        .opacity(0.25)
                }
                .buttonStyle(.plain)
                .frame(width: 24)
                .help("Remove \(city.name)")
                .accessibilityLabel("Remove \(city.name)")
            }
        }
        .padding(.horizontal, 8)
        .frame(minHeight: 42)
        .background(
            RoundedRectangle(cornerRadius: 8, style: .continuous)
                .fill(rowFill)
        )
        .overlay(
            RoundedRectangle(cornerRadius: 8, style: .continuous)
                .strokeBorder(isHighlighted ? Theme.accent(scheme).opacity(0.55) : Color.clear, lineWidth: 1)
        )
        .contextMenu {
            if let onRemove {
                Button("Remove \(city.name)", role: .destructive, action: onRemove)
            }
        }
        .onHover { isHovered = $0 }
    }

    private var rowFill: Color {
        if isHighlighted { return Theme.accent(scheme).opacity(scheme == .dark ? 0.16 : 0.10) }
        if isHovered { return Color.primary.opacity(0.07) }
        return Color.clear
    }
}

/// Compact cached temperature, agreement dot, SF symbol, and 12-hour rain/spread preview.
private struct CityGlanceBadge: View {
    let glance: CityGlance
    let timeZone: TimeZone
    let formatter: UnitFormatter

    @Environment(\.colorScheme) private var scheme

    var body: some View {
        if let temp = glance.temperature {
            VStack(alignment: .trailing, spacing: 1) {
                HStack(spacing: 4) {
                    Image(systemName: glance.symbolName)
                        .font(.system(size: 11, weight: .medium))
                        .foregroundStyle(glance.isRainExpected ? Theme.rain(scheme) : .secondary)
                    Text(formatter.temperature(temp.median))
                        .font(.system(size: 13, weight: .semibold))
                        .monospacedDigit()
                    if let confidence = glance.confidence {
                        Circle()
                            .fill(Theme.color(for: confidence, scheme: scheme))
                            .frame(width: 5.5, height: 5.5)
                    }
                }
                if let subtitle = detailText {
                    Text(subtitle.text)
                        .font(.system(size: 10, weight: subtitle.isRain ? .medium : .regular))
                        .monospacedDigit()
                        .foregroundStyle(subtitle.isRain ? Theme.rain(scheme) : .secondary)
                }
            }
            .opacity(glance.isStale() ? 0.68 : 1.0)
            .fixedSize()
        }
    }

    private var detailText: (text: String, isRain: Bool)? {
        if glance.isRainExpected {
            if glance.isRainNow() {
                return ("Rain now", true)
            }
            if let rainStart = glance.rainStart {
                return ("Rain \(TimeLabels(timeZone: timeZone).time(rainStart))", true)
            }
            if let outlook = glance.rainOutlook, outlook.totalModels >= 2 {
                return ("\(outlook.rainyModels)/\(outlook.totalModels) rain", true)
            }
            return ("Rain · 12h", true)
        }
        if let temp = glance.temperature, temp.count >= 2 {
            return (formatter.halfSpread(temp), false)
        }
        return nil
    }
}

/// Minimalist keyboard shortcut badge (`⌘1`–`⌘9`, `⌘0`).
private struct ShortcutKeycap: View {
    let label: String
    let contrast: ColorSchemeContrast

    @Environment(\.colorScheme) private var scheme

    var body: some View {
        Text(label)
            .font(.system(size: 10, weight: .medium))
            .monospacedDigit()
            .foregroundStyle(.secondary)
            .frame(minWidth: 24)
            .padding(.horizontal, 4)
            .padding(.vertical, 2)
            .background(
                RoundedRectangle(cornerRadius: 4, style: .continuous)
                    .fill(Theme.innerWash(scheme))
            )
            .overlay(
                RoundedRectangle(cornerRadius: 4, style: .continuous)
                    .strokeBorder(
                        Theme.border(scheme, contrast: contrast),
                        lineWidth: contrast == .increased ? 1 : 0.5
                    )
            )
            .accessibilityHidden(true)
    }
}
