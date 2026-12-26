// SPDX-License-Identifier: LGPL-3.0-only
import SwiftUI

/// Finds a city by name, shows cached multi-city live previews, and supports full keyboard navigation (`↑`/`↓`, `Return`, `⌘0`–`⌘9`).
struct CitySearchView: View {
    @ObservedObject var store: WeatherStore
    @Binding var isPresented: Bool

    private struct ResultItem: Equatable {
        let city: City
        let detail: String
    }

    private enum Phase: Equatable {
        case idle
        case searching
        case results([ResultItem])
        case failed(FetchFailure)
    }

    private enum NavItem: Hashable {
        case currentLocation
        case saved(City)
        case result(City)
    }

    private struct SearchTrigger: Equatable {
        let query: String
        let retryNonce: Int
    }

    @State private var query: String
    @State private var phase = Phase.idle
    @State private var highlightedIndex: Int?
    @State private var retryNonce = 0
    @State private var searchTracker = SearchGenerationTracker()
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
                        .accessibilityHidden(true)
                    TextField("Search for a city", text: $query)
                        .textFieldStyle(.plain)
                        .font(.system(size: 13.5))
                        .focused($isFocused)
                        .onSubmit(confirmSelection)
                        .accessibilityLabel("Search for a city")
                        .accessibilityHint("Type at least 2 characters to search worldwide cities")
                    if phase == .searching {
                        ProgressView().controlSize(.small)
                            .accessibilityLabel("Searching")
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
                        .accessibilityHint("Close city search")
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

            if case let .results(items) = phase, !items.isEmpty {
                Rectangle()
                    .fill(Theme.border(scheme, contrast: effectiveContrast))
                    .frame(height: effectiveContrast == .increased ? 1 : 0.5)
                HStack(spacing: 10) {
                    Text("↑↓ Navigate")
                    Text("↩ Select")
                    if store.city != nil {
                        Text("Esc Close")
                    }
                    Spacer(minLength: 0)
                }
                .font(.system(size: 10, weight: .medium))
                .foregroundStyle(.secondary)
                .padding(.horizontal, Theme.margin)
                .frame(height: 26)
                .accessibilityHidden(true)
            } else if !store.cities.isEmpty, case .idle = phase {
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
                .accessibilityHidden(true)
            }
        }
        .task(id: SearchTrigger(query: query, retryNonce: retryNonce)) { await search() }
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
        .onValueChange(of: store.cities.count) { _ in
            if let idx = highlightedIndex, idx >= navigableItems.count {
                highlightedIndex = navigableItems.isEmpty ? nil : navigableItems.count - 1
            }
        }
    }

    private var matchingSavedCities: [City] {
        guard !sanitizedQuery.isEmpty else { return [] }
        return store.cities.filter { $0.matchesSearchQuery(sanitizedQuery) }
    }

    private var navigableItems: [NavItem] {
        switch phase {
        case let .results(items) where items.isEmpty:
            return matchingSavedCities.map(NavItem.saved)
        case let .results(items):
            return items.map { .result($0.city) }
        case .failed:
            return matchingSavedCities.map(NavItem.saved)
        case .idle, .searching:
            return [.currentLocation] + store.cities.map(NavItem.saved)
        }
    }

    @ViewBuilder
    private var content: some View {
        switch phase {
        case let .results(items) where items.isEmpty:
            VStack(spacing: 10) {
                Image(systemName: "magnifyingglass")
                    .font(.system(size: 22, weight: .light))
                    .foregroundStyle(.secondary)
                    .accessibilityHidden(true)
                Text("No city matches \"\(sanitizedQuery)\".")
                    .font(.system(size: 13, weight: .medium))
                    .foregroundStyle(.primary)
                    .multilineTextAlignment(.center)
                Text("Check spelling or try a nearby larger city.")
                    .font(.system(size: 11.5))
                    .foregroundStyle(.secondary)
                    .multilineTextAlignment(.center)
                Button("Clear Search") {
                    query = ""
                    highlightedIndex = nil
                    isFocused = true
                }
                .controlSize(.small)
            }
            .frame(maxWidth: .infinity)
            .padding(.vertical, 32)
            .padding(.horizontal, 24)

            let localMatches = City.disambiguatedSaved(matchingSavedCities)
            if !localMatches.isEmpty {
                Text("Saved matches")
                    .textCase(.uppercase)
                    .font(.system(size: 10, weight: .semibold))
                    .tracking(0.6)
                    .foregroundStyle(.secondary)
                    .padding(.horizontal, 8)
                    .padding(.top, 4)
                    .padding(.bottom, 4)
                    .accessibilityAddTraits(.isHeader)
                ForEach(Array(localMatches.enumerated()), id: \.element.city.id) { index, item in
                    let city = item.city
                    let isSelected = city.id == store.city?.id && store.city?.isCurrentLocation != true
                    CityRow(
                        city: city,
                        detail: item.detail,
                        isSelected: isSelected,
                        isSavedResult: false,
                        isHighlighted: highlightedIndex == index,
                        glance: store.cityGlances[city.id],
                        formatter: store.formatter,
                        uses24Hours: store.resolvedUses24Hours,
                        shortcutHint: nil,
                        onMoveUp: nil,
                        onMoveDown: nil,
                        onRemove: nil
                    ) {
                        pick(city)
                    }
                    .id(NavItem.saved(city))
                }
            }
        case let .results(items):
            ForEach(Array(items.enumerated()), id: \.element.city.id) { index, item in
                let saved = store.isCitySaved(item.city)
                CityRow(
                    city: item.city,
                    detail: item.detail,
                    isSelected: store.city.map { $0.matchesSavedCity(item.city) && !$0.isCurrentLocation } ?? false,
                    isSavedResult: saved,
                    isHighlighted: highlightedIndex == index,
                    glance: nil,
                    formatter: store.formatter,
                    uses24Hours: store.resolvedUses24Hours,
                    shortcutHint: nil,
                    onMoveUp: nil,
                    onMoveDown: nil,
                    onRemove: nil
                ) {
                    pick(item.city)
                }
                .id(NavItem.result(item.city))
            }
        case let .failed(failure):
            VStack(spacing: 10) {
                Image(systemName: failureIcon(for: failure))
                    .font(.system(size: 22, weight: .light))
                    .foregroundStyle(Theme.warning(scheme))
                    .accessibilityHidden(true)
                Text("Couldn't search cities")
                    .font(.system(size: 13, weight: .semibold))
                Text(failure.message)
                    .font(.system(size: 11.5))
                    .foregroundStyle(.secondary)
                    .multilineTextAlignment(.center)
                Button("Try Again") {
                    retrySearch()
                }
                .controlSize(.small)
                .accessibilityHint("Retry searching for \(sanitizedQuery)")
            }
            .frame(maxWidth: .infinity)
            .padding(.vertical, 26)
            .padding(.horizontal, 24)

            let localMatches = City.disambiguatedSaved(matchingSavedCities)
            if !localMatches.isEmpty {
                Text("Saved matches")
                    .textCase(.uppercase)
                    .font(.system(size: 10, weight: .semibold))
                    .tracking(0.6)
                    .foregroundStyle(.secondary)
                    .padding(.horizontal, 8)
                    .padding(.top, 4)
                    .padding(.bottom, 4)
                    .accessibilityAddTraits(.isHeader)
                ForEach(Array(localMatches.enumerated()), id: \.element.city.id) { index, item in
                    let city = item.city
                    let isSelected = city.id == store.city?.id && store.city?.isCurrentLocation != true
                    CityRow(
                        city: city,
                        detail: item.detail,
                        isSelected: isSelected,
                        isSavedResult: false,
                        isHighlighted: highlightedIndex == index,
                        glance: store.cityGlances[city.id],
                        formatter: store.formatter,
                        uses24Hours: store.resolvedUses24Hours,
                        shortcutHint: nil,
                        onMoveUp: nil,
                        onMoveDown: nil,
                        onRemove: nil
                    ) {
                        pick(city)
                    }
                    .id(NavItem.saved(city))
                }
            }
        case .idle, .searching:
            if sanitizedQuery.count == 1 {
                Text("Type at least 2 characters to search worldwide cities.")
                    .font(.system(size: 11))
                    .foregroundStyle(.secondary)
                    .padding(.horizontal, 8)
                    .padding(.vertical, 4)
            }
            let located = store.locatedCity ?? (store.city?.isCurrentLocation == true ? store.city : nil)
            let locatedGlance = located.flatMap { store.cityGlances[$0.id] }
            CurrentLocationRow(
                locatedCity: located,
                isSelected: store.city?.isCurrentLocation == true,
                isHighlighted: highlightedIndex == 0,
                glance: locatedGlance,
                formatter: store.formatter,
                uses24Hours: store.resolvedUses24Hours,
                shortcutHint: "⌘0"
            ) {
                store.useCurrentLocation()
                isPresented = false
            }
            .id(NavItem.currentLocation)

            if store.cities.isEmpty {
                VStack(spacing: 8) {
                    Image(systemName: "cloud.sun.fill")
                        .symbolRenderingMode(.palette)
                        .foregroundStyle(Theme.accent(scheme), Color(hex: scheme == .dark ? 0xF5BE41 : 0xE5980B))
                        .font(.system(size: 26, weight: .medium))
                        .accessibilityHidden(true)
                    Text("Compare weather models")
                        .font(.system(size: 13.5, weight: .semibold))
                        .foregroundStyle(.primary)
                        .accessibilityAddTraits(.isHeader)
                    Text("Skysplit compares leading forecast models side by side for any city — showing where they agree and where they split.")
                        .font(.system(size: 11.5))
                        .foregroundStyle(.secondary)
                        .multilineTextAlignment(.center)
                    Text("Search above or pick Current location to start.")
                        .font(.system(size: 11, weight: .medium))
                        .foregroundStyle(.secondary)
                        .multilineTextAlignment(.center)
                        .padding(.top, 2)
                }
                .frame(maxWidth: .infinity)
                .padding(.vertical, 30)
                .padding(.horizontal, 24)
                .accessibilityElement(children: .combine)
            } else {
                Text("Saved cities")
                    .textCase(.uppercase)
                    .font(.system(size: 10, weight: .semibold))
                    .tracking(0.6)
                    .foregroundStyle(.secondary)
                    .padding(.horizontal, 8)
                    .padding(.top, 8)
                    .padding(.bottom, 4)
                    .accessibilityAddTraits(.isHeader)
                let savedItems = City.disambiguatedSaved(store.cities)
                ForEach(Array(savedItems.enumerated()), id: \.element.city.id) { index, item in
                    let city = item.city
                    let isSelected = city.id == store.city?.id && store.city?.isCurrentLocation != true
                    CityRow(
                        city: city,
                        detail: item.detail,
                        isSelected: isSelected,
                        isSavedResult: false,
                        isHighlighted: highlightedIndex == index + 1,
                        glance: store.cityGlances[city.id],
                        formatter: store.formatter,
                        uses24Hours: store.resolvedUses24Hours,
                        shortcutHint: index < 9 ? "⌘\(index + 1)" : nil,
                        onMoveUp: index > 0 ? {
                            store.moveSavedCity(from: index, to: index - 1)
                        } : nil,
                        onMoveDown: index + 1 < savedItems.count ? {
                            store.moveSavedCity(from: index, to: index + 1)
                        } : nil,
                        onRemove: store.cities.count > 1 ? {
                            store.remove(city)
                            if let current = highlightedIndex, current >= navigableItems.count {
                                highlightedIndex = navigableItems.isEmpty ? nil : navigableItems.count - 1
                            }
                        } : nil
                    ) {
                        pick(city)
                    }
                    .id(NavItem.saved(city))
                }
            }
        }
    }

    private func failureIcon(for failure: FetchFailure) -> String {
        switch failure {
        case .offline: return "wifi.slash"
        case .captivePortal: return "wifi.exclamationmark"
        case .timedOut: return "clock.badge.exclamationmark"
        case .rateLimited: return "hourglass"
        default: return "exclamationmark.triangle"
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
        if case .failed = phase {
            retrySearch()
            return
        }
        if case let .results(items) = phase, let first = items.first?.city {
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

    private var sanitizedQuery: String {
        ForecastAPI.sanitizeGeocodingQuery(query)
    }

    private func pick(_ city: City) {
        store.select(city)
        isPresented = false
    }

    private func retrySearch() {
        retryNonce &+= 1
    }

    /// Runs again each time the text changes or Retry is tapped; monotonic generation prevents stale overwrites.
    private func search() async {
        highlightedIndex = nil
        let generation = searchTracker.begin()
        let text = sanitizedQuery
        // The service only matches names from two letters on.
        guard text.count >= 2 else {
            phase = .idle
            return
        }
        phase = .searching
        // Waits for a pause in typing.
        try? await Task.sleep(nanoseconds: 300_000_000)
        guard !Task.isCancelled, searchTracker.isCurrent(generation) else { return }
        guard let result = await store.searchCitiesCancellable(text) else { return }
        guard !Task.isCancelled, searchTracker.isCurrent(generation) else { return }
        switch result {
        case let .success(cities):
            phase = .results(City.disambiguated(cities).map { ResultItem(city: $0.city, detail: $0.detail) })
        case let .failure(failure):
            phase = .failed(failure)
        }
    }
}

private struct CurrentLocationRow: View {
    let locatedCity: City?
    let isSelected: Bool
    let isHighlighted: Bool
    let glance: CityGlance?
    let formatter: UnitFormatter
    let uses24Hours: Bool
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
                    .accessibilityHidden(true)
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
                        uses24Hours: uses24Hours,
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
        .accessibilityLabel(spokenLabel)
        .accessibilityAddTraits(isSelected ? .isSelected : [])
        .background(
            RoundedRectangle(cornerRadius: 8, style: .continuous)
                .fill(rowFill)
        )
        .overlay(
            RoundedRectangle(cornerRadius: 8, style: .continuous)
                .strokeBorder(
                    isHighlighted ? Theme.accent(scheme).opacity(effectiveContrast == .increased ? 0.85 : 0.55) : Color.clear,
                    lineWidth: effectiveContrast == .increased ? 1.5 : 1
                )
        )
        .onHover { isHovered = $0 }
    }

    private var spokenLabel: String {
        var parts = ["Current location"]
        if let locatedCity, locatedCity.name != City.currentLocationName {
            parts.append(locatedCity.name)
        }
        if let temp = glance?.temperature {
            parts.append("\(formatter.temperature(temp.median)) \(formatter.temperature.spokenName)")
        }
        if isSelected { parts.append("selected") }
        return parts.joined(separator: ", ")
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
    let isSavedResult: Bool
    let isHighlighted: Bool
    let glance: CityGlance?
    let formatter: UnitFormatter
    let uses24Hours: Bool
    let shortcutHint: String?
    let onMoveUp: (() -> Void)?
    let onMoveDown: (() -> Void)?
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
                        .accessibilityHidden(true)
                    VStack(alignment: .leading, spacing: 1) {
                        HStack(spacing: 5) {
                            Text(city.name)
                                .font(.system(size: 13, weight: isSelected ? .semibold : .medium))
                            if isSavedResult {
                                Text("Saved")
                                    .font(.system(size: 9.5, weight: .semibold))
                                    .foregroundStyle(Theme.accent(scheme))
                                    .padding(.horizontal, 5)
                                    .padding(.vertical, 1)
                                    .background(Capsule().fill(Theme.accent(scheme).opacity(scheme == .dark ? 0.18 : 0.10)))
                            }
                        }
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
                            uses24Hours: uses24Hours,
                            formatter: formatter
                        )
                    }
                }
                .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .accessibilityElement(children: .combine)
            .accessibilityLabel(spokenLabel)
            .accessibilityAddTraits(isSelected ? .isSelected : [])
            .modifier(CityRowAccessibilityActions(
                cityName: city.name,
                onMoveUp: onMoveUp,
                onMoveDown: onMoveDown,
                onRemove: onRemove
            ))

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
                .strokeBorder(
                    isHighlighted ? Theme.accent(scheme).opacity(effectiveContrast == .increased ? 0.85 : 0.55) : Color.clear,
                    lineWidth: effectiveContrast == .increased ? 1.5 : 1
                )
        )
        .contextMenu {
            if let onMoveUp {
                Button("Move Up", action: onMoveUp)
            }
            if let onMoveDown {
                Button("Move Down", action: onMoveDown)
            }
            if (onMoveUp != nil || onMoveDown != nil) && onRemove != nil {
                Divider()
            }
            if let onRemove {
                Button("Remove \(city.name)", role: .destructive, action: onRemove)
            }
        }
        .onHover { isHovered = $0 }
    }

    private var spokenLabel: String {
        var parts = [city.name]
        if !detail.isEmpty { parts.append(detail) }
        if isSavedResult { parts.append("already saved") }
        if let temp = glance?.temperature {
            parts.append("\(formatter.temperature(temp.median)) \(formatter.temperature.spokenName)")
        }
        if isSelected { parts.append("selected") }
        return parts.joined(separator: ", ")
    }

    private var rowFill: Color {
        if isHighlighted { return Theme.accent(scheme).opacity(scheme == .dark ? 0.16 : 0.10) }
        if isHovered { return Color.primary.opacity(0.07) }
        return Color.clear
    }
}

private struct CityRowAccessibilityActions: ViewModifier {
    let cityName: String
    let onMoveUp: (() -> Void)?
    let onMoveDown: (() -> Void)?
    let onRemove: (() -> Void)?

    func body(content: Content) -> some View {
        content
            .modifier(OptionalAccessibilityAction(label: "Move \(cityName) up", action: onMoveUp))
            .modifier(OptionalAccessibilityAction(label: "Move \(cityName) down", action: onMoveDown))
            .modifier(OptionalAccessibilityAction(label: "Remove \(cityName)", action: onRemove))
    }
}

private struct OptionalAccessibilityAction: ViewModifier {
    let label: String
    let action: (() -> Void)?

    func body(content: Content) -> some View {
        if let action {
            content.accessibilityAction(named: Text(label), action)
        } else {
            content
        }
    }
}

/// Compact cached temperature, agreement dot, SF symbol, and 12-hour rain/spread preview.
private struct CityGlanceBadge: View {
    let glance: CityGlance
    let timeZone: TimeZone
    let uses24Hours: Bool
    let formatter: UnitFormatter

    @Environment(\.colorScheme) private var scheme

    var body: some View {
        if let temp = glance.temperature {
            VStack(alignment: .trailing, spacing: 1) {
                HStack(spacing: 4) {
                    Image(systemName: glance.symbolName)
                        .font(.system(size: 11, weight: .medium))
                        .foregroundStyle(glance.isRainExpected ? Theme.rain(scheme) : .secondary)
                        .accessibilityHidden(true)
                    Text(formatter.temperature(temp.median))
                        .font(.system(size: 13, weight: .semibold))
                        .monospacedDigit()
                    if let confidence = glance.confidence {
                        Circle()
                            .fill(Theme.color(for: confidence, scheme: scheme))
                            .frame(width: 5.5, height: 5.5)
                            .accessibilityHidden(true)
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
                return ("Rain \(TimeLabels(timeZone: timeZone, uses24Hours: uses24Hours).time(rainStart))", true)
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
