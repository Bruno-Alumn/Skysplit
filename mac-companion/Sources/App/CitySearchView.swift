// SPDX-License-Identifier: LGPL-3.0-only
import SwiftUI

fileprivate enum CitySearchNavItem: Hashable {
    case currentLocation
    case saved(City)
    case result(City)
}

fileprivate enum CitySearchFocus: Hashable {
    case field
    case clear
    case done
    case row(CitySearchNavItem)
    case remove(Int)
}

/// Finds a city by name, shows cached multi-city live previews, and supports full keyboard navigation (`↑`/`↓`, `Return`, `Tab`, `⌘0`–`⌘9`).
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

    private struct SearchTrigger: Equatable {
        let query: String
        let retryNonce: Int
    }

    private let initialQuery: String
    private let initialHighlightedIndex: Int?
    private let autoFocus: Bool

    @State private var query: String
    @State private var phase = Phase.idle
    @State private var highlightedIndex: Int?
    @State private var hasAppliedInitialResultsHighlight = false
    @State private var retryNonce = 0
    @State private var searchTracker = SearchGenerationTracker()
    @FocusState private var focus: CitySearchFocus?
    @Environment(\.colorScheme) private var scheme
    @Environment(\.colorSchemeContrast) private var contrast
    @Environment(\.displayAccessibility) private var displayAccessibility
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    init(
        store: WeatherStore,
        isPresented: Binding<Bool>,
        query: String = "",
        initialHighlightedIndex: Int? = nil,
        autoFocus: Bool = true
    ) {
        self.store = store
        _isPresented = isPresented
        self.initialQuery = query
        self.initialHighlightedIndex = initialHighlightedIndex
        self.autoFocus = autoFocus
        _query = State(initialValue: query)
        _highlightedIndex = State(initialValue: initialHighlightedIndex)
    }

    var body: some View {
        let effectiveContrast = displayAccessibility?.resolvedContrast(contrast) ?? contrast
        let increased = effectiveContrast == .increased
        let secondaryTint: Color = increased ? Color.primary.opacity(0.80) : Color.secondary
        let promptColor: Color = scheme == .dark
            ? Color.white.opacity(increased ? 0.58 : 0.42)
            : Color.black.opacity(increased ? 0.56 : 0.42)
        let hairlineHeight: CGFloat = increased ? 1 : 0.5

        VStack(spacing: 0) {
            HStack(spacing: 8) {
                HStack(spacing: 6) {
                    Image(systemName: "magnifyingglass")
                        .font(.system(size: 11.5, weight: .medium))
                        .foregroundStyle(secondaryTint)
                        .accessibilityHidden(true)
                    ZStack(alignment: .leading) {
                        if query.isEmpty {
                            Text("Search for a city")
                                .font(.system(size: 12.5))
                                .foregroundStyle(promptColor)
                                .lineLimit(1)
                                .allowsHitTesting(false)
                                .accessibilityHidden(true)
                        }
                        TextField("", text: $query)
                            .textFieldStyle(.plain)
                            .font(.system(size: 12.5))
                            .focused($focus, equals: .field)
                            .suppressSystemFocusEffect()
                            .onSubmit(confirmSelection)
                            .accessibilityLabel("Search for a city")
                            .accessibilityHint("Type at least 2 characters to search cities")
                    }
                    if phase == .searching {
                        ProgressView().controlSize(.mini)
                            .accessibilityLabel("Searching")
                    } else if !query.isEmpty {
                        Button {
                            query = ""
                            highlightedIndex = nil
                            focus = .field
                        } label: {
                            Image(systemName: "xmark.circle.fill")
                                .font(.system(size: 11.5))
                                .foregroundStyle(secondaryTint)
                                .frame(width: 16, height: 16)
                                .contentShape(Circle())
                        }
                        .buttonStyle(.plain)
                        .focused($focus, equals: .clear)
                        .keyboardFocusRing(
                            isCapsule: true,
                            isFocusedOverride: focus == .clear,
                            demoTarget: .searchClear
                        )
                        .help("Clear search")
                        .accessibilityLabel("Clear search")
                    }
                }
                .padding(.horizontal, 8)
                .frame(height: 24)
                .background(
                    RoundedRectangle(cornerRadius: Theme.controlRadius, style: .continuous)
                        .fill(Theme.innerWash(scheme))
                )
                .overlay(
                    RoundedRectangle(cornerRadius: Theme.controlRadius, style: .continuous)
                        .strokeBorder(
                            Theme.border(scheme, contrast: effectiveContrast),
                            lineWidth: hairlineHeight
                        )
                )
                .keyboardFocusRing(
                    cornerRadius: Theme.controlRadius,
                    isFocusedOverride: focus == .field,
                    demoTarget: .searchField
                )

                if store.city != nil {
                    Button("Done") { isPresented = false }
                        .buttonStyle(InstrumentButtonStyle(minHeight: 24, horizontalPadding: 10))
                        .focused($focus, equals: .done)
                        .keyboardFocusRing(
                            cornerRadius: Theme.controlRadius,
                            isFocusedOverride: focus == .done,
                            demoTarget: .searchDone
                        )
                        .keyboardShortcut(.cancelAction)
                        .accessibilityHint("Close city search")
                }
            }
            .padding(.horizontal, Theme.margin)
            .frame(height: 40)
            Rectangle()
                .fill(Theme.border(scheme, contrast: effectiveContrast))
                .frame(height: hairlineHeight)

            ScrollViewReader { proxy in
                ScrollView(.vertical) {
                    VStack(alignment: .leading, spacing: 2) {
                        content
                    }
                    .padding(.horizontal, Theme.margin)
                    .padding(.vertical, 8)
                }
                .onValueChange(of: highlightedIndex) { newIndex in
                    if let newIndex, navigableItems.indices.contains(newIndex) {
                        scrollToItem(navigableItems[newIndex], using: proxy)
                    }
                }
                .onValueChange(of: focus) { newFocus in
                    switch newFocus {
                    case let .row(item):
                        highlightedIndex = nil
                        scrollToItem(item, using: proxy)
                    case .remove, .done, .clear:
                        highlightedIndex = nil
                    case .field, nil:
                        break
                    }
                }
            }
        }
        .task(id: SearchTrigger(query: query, retryNonce: retryNonce)) { await search() }
        .task {
            store.refreshCityGlances()
            // Focus the search field when opened fresh; leave pre-filled snapshots without a stale selection highlight.
            guard autoFocus, query.isEmpty, highlightedIndex == nil else { return }
            try? await Task.sleep(nanoseconds: 150_000_000)
            focus = .field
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

    private func scrollToItem(_ item: CitySearchNavItem, using proxy: ScrollViewProxy) {
        if reduceMotion {
            proxy.scrollTo(item, anchor: .center)
        } else {
            withAnimation(.easeOut(duration: 0.12)) {
                proxy.scrollTo(item, anchor: .center)
            }
        }
    }

    private var matchingSavedCities: [City] {
        guard !sanitizedQuery.isEmpty else { return [] }
        return store.cities.filter { $0.matchesSearchQuery(sanitizedQuery) }
    }

    private var navigableItems: [CitySearchNavItem] {
        switch phase {
        case let .results(items) where items.isEmpty:
            return matchingSavedCities.map(CitySearchNavItem.saved)
        case let .results(items):
            return items.map { .result($0.city) }
        case .failed:
            return matchingSavedCities.map(CitySearchNavItem.saved)
        case .idle, .searching:
            return [.currentLocation] + store.cities.map(CitySearchNavItem.saved)
        }
    }

    @ViewBuilder
    private var content: some View {
        let effectiveContrast = displayAccessibility?.resolvedContrast(contrast) ?? contrast
        let secondaryTint: Color = effectiveContrast == .increased ? Color.primary.opacity(0.80) : Color.secondary
        switch phase {
        case let .results(items) where items.isEmpty:
            VStack(spacing: 12) {
                Image(systemName: "magnifyingglass")
                    .font(.system(size: 22, weight: .light))
                    .foregroundStyle(secondaryTint)
                    .accessibilityHidden(true)
                VStack(spacing: 4) {
                    Text("No city matches \"\(sanitizedQuery)\"")
                        .font(.system(size: 13.5, weight: .semibold))
                        .foregroundStyle(.primary)
                        .multilineTextAlignment(.center)
                    Text("Check spelling or try a nearby larger city.")
                        .font(.system(size: 11.5))
                        .foregroundStyle(secondaryTint)
                        .multilineTextAlignment(.center)
                        .frame(maxWidth: 270)
                }
                .accessibilityElement(children: .combine)
                Button("Clear Search") {
                    query = ""
                    highlightedIndex = nil
                    focus = .field
                }
                .buttonStyle(InstrumentButtonStyle(minHeight: 24, horizontalPadding: 10))
                .keyboardFocusRing(cornerRadius: Theme.controlRadius)
            }
            .frame(maxWidth: .infinity)
            .padding(.vertical, 28)
            .padding(.horizontal, 24)

            let localMatches = City.disambiguatedSaved(matchingSavedCities)
            if !localMatches.isEmpty {
                SectionEyebrow("Saved matches")
                    .padding(.top, 4)
                    .padding(.bottom, 4)
                ForEach(Array(localMatches.enumerated()), id: \.element.city.id) { index, item in
                    let city = item.city
                    let isSelected = city.id == store.city?.id && store.city?.isCurrentLocation != true
                    CityRow(
                        city: city,
                        navItem: .saved(city),
                        detail: item.detail,
                        isSelected: isSelected,
                        isSavedResult: false,
                        isHighlighted: highlightedIndex == index,
                        focus: $focus,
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
                    .id(CitySearchNavItem.saved(city))
                }
            }
        case let .results(items):
            ForEach(Array(items.enumerated()), id: \.element.city.id) { index, item in
                let saved = store.isCitySaved(item.city)
                CityRow(
                    city: item.city,
                    navItem: .result(item.city),
                    detail: item.detail,
                    isSelected: store.city.map { $0.matchesSavedCity(item.city) && !$0.isCurrentLocation } ?? false,
                    isSavedResult: saved,
                    isHighlighted: highlightedIndex == index,
                    demoTarget: index == 0 ? .searchFirstResultRow : nil,
                    focus: $focus,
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
                .id(CitySearchNavItem.result(item.city))
            }
        case let .failed(failure):
            VStack(spacing: 12) {
                Image(systemName: failureIcon(for: failure))
                    .font(.system(size: 22, weight: .light))
                    .foregroundStyle(Theme.warning(scheme))
                    .accessibilityHidden(true)
                VStack(spacing: 4) {
                    Text(failure == .offline ? "Offline" : "Couldn't search cities")
                        .font(.system(size: 13.5, weight: .semibold))
                        .foregroundStyle(.primary)
                    Text(failure.message)
                        .font(.system(size: 11.5))
                        .foregroundStyle(secondaryTint)
                        .multilineTextAlignment(.center)
                        .frame(maxWidth: 270)
                }
                .accessibilityElement(children: .combine)
                Button("Try Again") {
                    retrySearch()
                }
                .buttonStyle(InstrumentButtonStyle(minHeight: 24, horizontalPadding: 10))
                .keyboardFocusRing(cornerRadius: Theme.controlRadius)
                .accessibilityHint("Retry searching for \(sanitizedQuery)")
            }
            .frame(maxWidth: .infinity)
            .padding(.vertical, 28)
            .padding(.horizontal, 24)

            let localMatches = City.disambiguatedSaved(matchingSavedCities)
            if !localMatches.isEmpty {
                SectionEyebrow("Saved matches")
                    .padding(.top, 4)
                    .padding(.bottom, 4)
                ForEach(Array(localMatches.enumerated()), id: \.element.city.id) { index, item in
                    let city = item.city
                    let isSelected = city.id == store.city?.id && store.city?.isCurrentLocation != true
                    CityRow(
                        city: city,
                        navItem: .saved(city),
                        detail: item.detail,
                        isSelected: isSelected,
                        isSavedResult: false,
                        isHighlighted: highlightedIndex == index,
                        focus: $focus,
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
                    .id(CitySearchNavItem.saved(city))
                }
            }
        case .idle, .searching:
            if sanitizedQuery.count == 1 {
                Text("Type 2 or more characters to search.")
                    .font(.system(size: 11))
                    .foregroundStyle(secondaryTint)
                    .padding(.horizontal, 2)
                    .padding(.vertical, 4)
            }
            let located = store.locatedCity ?? (store.city?.isCurrentLocation == true ? store.city : nil)
            let locatedGlance = located.flatMap { store.cityGlances[$0.id] }
            CurrentLocationRow(
                locatedCity: located,
                isSelected: store.city?.isCurrentLocation == true,
                isHighlighted: highlightedIndex == 0,
                demoTarget: .searchCurrentLocation,
                focus: $focus,
                glance: locatedGlance,
                formatter: store.formatter,
                uses24Hours: store.resolvedUses24Hours,
                shortcutHint: "⌘0"
            ) {
                store.useCurrentLocation()
                isPresented = false
            }
            .id(CitySearchNavItem.currentLocation)

            if store.cities.isEmpty {
                VStack(spacing: 10) {
                    Image(systemName: "mappin.and.ellipse")
                        .font(.system(size: 22, weight: .light))
                        .foregroundStyle(secondaryTint)
                        .accessibilityHidden(true)
                    VStack(spacing: 4) {
                        Text("No saved cities")
                            .font(.system(size: 13.5, weight: .semibold))
                            .foregroundStyle(.primary)
                            .accessibilityAddTraits(.isHeader)
                        Text("Search above or use Current location.")
                            .font(.system(size: 11.5))
                            .foregroundStyle(secondaryTint)
                            .multilineTextAlignment(.center)
                            .frame(maxWidth: 260)
                    }
                }
                .frame(maxWidth: .infinity)
                .padding(.vertical, 28)
                .padding(.horizontal, 24)
                .accessibilityElement(children: .combine)
            } else {
                SectionEyebrow("Saved cities")
                    .padding(.top, 10)
                    .padding(.bottom, 4)
                let savedItems = City.disambiguatedSaved(store.cities)
                ForEach(Array(savedItems.enumerated()), id: \.element.city.id) { index, item in
                    let city = item.city
                    let isSelected = city.id == store.city?.id && store.city?.isCurrentLocation != true
                    CityRow(
                        city: city,
                        navItem: .saved(city),
                        detail: item.detail,
                        isSelected: isSelected,
                        isSavedResult: false,
                        isHighlighted: highlightedIndex == index + 1,
                        demoTarget: index == 0 ? .searchFirstSavedRow : nil,
                        removeDemoTarget: index == 1 ? .searchRemoveCity : nil,
                        focus: $focus,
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
                            removeSavedCity(city)
                        } : nil
                    ) {
                        pick(city)
                    }
                    .id(CitySearchNavItem.saved(city))
                }
            }
        }
    }

    private func removeSavedCity(_ city: City) {
        let wasFocusedOnRemoved = focus == .remove(city.id) || focus == .row(.saved(city))
        store.remove(city)
        let items = navigableItems
        if let current = highlightedIndex, current >= items.count {
            highlightedIndex = items.isEmpty ? nil : items.count - 1
        }
        if wasFocusedOnRemoved {
            focus = items.first.map(CitySearchFocus.row) ?? .field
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
            let items = navigableItems
            let focusedIndex: Int? = {
                switch focus {
                case let .row(item):
                    return items.firstIndex(of: item)
                case let .remove(cityID):
                    return items.firstIndex {
                        if case let .saved(city) = $0 { return city.id == cityID }
                        return false
                    }
                default:
                    return nil
                }
            }()
            let next = PopoverShortcuts.moveSelection(
                from: focusedIndex ?? highlightedIndex,
                by: delta,
                count: items.count
            )
            if focus == .field || focus == nil {
                highlightedIndex = next
            } else if let next, items.indices.contains(next) {
                highlightedIndex = nil
                focus = .row(items[next])
            }
        case .confirm:
            confirmSelection()
        case .dismiss, .selectCity, .selectCurrentLocation:
            break
        }
    }

    private func confirmSelection() {
        switch focus {
        case .done:
            isPresented = false
            return
        case .clear:
            query = ""
            highlightedIndex = nil
            focus = .field
            return
        case let .row(item):
            activate(item)
            return
        case let .remove(cityID):
            if store.cities.count > 1, let city = store.cities.first(where: { $0.id == cityID }) {
                removeSavedCity(city)
            }
            return
        case .field, nil:
            break
        }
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

    private func activate(_ item: CitySearchNavItem) {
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
        let generation = searchTracker.begin()
        let text = sanitizedQuery
        // The service only matches names from two letters on.
        guard text.count >= 2 else {
            if phase != .idle {
                highlightedIndex = nil
                phase = .idle
            }
            return
        }
        let preserveInitialHighlight = !hasAppliedInitialResultsHighlight
            && initialHighlightedIndex != nil
            && query == initialQuery
        if !preserveInitialHighlight {
            highlightedIndex = nil
        }
        if let demoFailure = store.demoSearchFailure {
            phase = .failed(demoFailure)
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
            let disambiguated = City.disambiguated(cities).map { ResultItem(city: $0.city, detail: $0.detail) }
            phase = .results(disambiguated)
            if preserveInitialHighlight, let target = initialHighlightedIndex {
                hasAppliedInitialResultsHighlight = true
                highlightedIndex = disambiguated.isEmpty ? nil : min(max(target, 0), disambiguated.count - 1)
            }
        case let .failure(failure):
            phase = .failed(failure)
        }
    }
}

private struct CurrentLocationRow: View {
    let locatedCity: City?
    let isSelected: Bool
    let isHighlighted: Bool
    var demoTarget: FocusDemoTarget? = nil
    let focus: FocusState<CitySearchFocus?>.Binding
    let glance: CityGlance?
    let formatter: UnitFormatter
    let uses24Hours: Bool
    let shortcutHint: String?
    let onPick: () -> Void

    @Environment(\.colorScheme) private var scheme
    @Environment(\.colorSchemeContrast) private var contrast
    @Environment(\.displayAccessibility) private var displayAccessibility
    @Environment(\.focusDemoTargets) private var focusDemoTargets
    @State private var isHovered = false

    private var effectiveContrast: ColorSchemeContrast {
        displayAccessibility?.resolvedContrast(contrast) ?? contrast
    }

    private var isRowFocused: Bool {
        focus.wrappedValue == .row(.currentLocation)
    }

    private var isRowDemoFocused: Bool {
        demoTarget.map { focusDemoTargets.contains($0) } ?? false
    }

    var body: some View {
        let secondaryTint: Color = effectiveContrast == .increased ? Color.primary.opacity(0.80) : Color.secondary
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
                            : "\(locatedCity.name), \(locatedCity.subtitle)"
                        Text(sub)
                            .font(.system(size: 11))
                            .foregroundStyle(secondaryTint)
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
            .frame(minHeight: 42)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .focused(focus, equals: .row(.currentLocation))
        .suppressSystemFocusEffect()
        .accessibilityElement(children: .combine)
        .accessibilityLabel(spokenLabel)
        .accessibilityAddTraits(isSelected ? .isSelected : [])
        .background(
            RoundedRectangle(cornerRadius: Theme.controlRadius, style: .continuous)
                .fill(rowFill)
        )
        .keyboardFocusRing(
            cornerRadius: Theme.controlRadius,
            isFocusedOverride: isRowFocused || isHighlighted,
            demoTarget: demoTarget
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
        let increased = effectiveContrast == .increased
        if isHighlighted || isRowFocused || isRowDemoFocused {
            return Theme.accent(scheme).opacity(increased ? (scheme == .dark ? 0.22 : 0.14) : (scheme == .dark ? 0.16 : 0.10))
        }
        if isHovered { return Color.primary.opacity(increased ? 0.11 : 0.07) }
        return Color.clear
    }
}

private struct CityRow: View {
    let city: City
    let navItem: CitySearchNavItem
    let detail: String
    let isSelected: Bool
    let isSavedResult: Bool
    let isHighlighted: Bool
    var demoTarget: FocusDemoTarget? = nil
    var removeDemoTarget: FocusDemoTarget? = nil
    let focus: FocusState<CitySearchFocus?>.Binding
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
    @Environment(\.focusDemoTargets) private var focusDemoTargets
    @State private var isHovered = false

    private var effectiveContrast: ColorSchemeContrast {
        displayAccessibility?.resolvedContrast(contrast) ?? contrast
    }

    private var isRowFocused: Bool {
        focus.wrappedValue == .row(navItem)
    }

    private var isRemoveFocused: Bool {
        focus.wrappedValue == .remove(city.id)
    }

    private var isRemoveDemoFocused: Bool {
        removeDemoTarget.map { focusDemoTargets.contains($0) } ?? false
    }

    private var isRowDemoFocused: Bool {
        demoTarget.map { focusDemoTargets.contains($0) } ?? false
    }

    var body: some View {
        let increased = effectiveContrast == .increased
        let secondaryTint: Color = increased ? Color.primary.opacity(0.80) : Color.secondary
        let showRemove = onRemove != nil && (isHovered || isRowFocused || isHighlighted || isRemoveFocused || isRemoveDemoFocused)

        HStack(spacing: 8) {
            Button(action: onPick) {
                HStack(spacing: 8) {
                    Image(systemName: isSelected ? "checkmark" : "mappin")
                        .font(.system(size: 11, weight: .semibold))
                        .foregroundStyle(isSelected ? Theme.accent(scheme) : (increased ? Color.primary.opacity(0.78) : Color.secondary))
                        .frame(width: 16)
                        .accessibilityHidden(true)
                    VStack(alignment: .leading, spacing: 1) {
                        HStack(spacing: 5) {
                            Text(city.name)
                                .font(.system(size: 13, weight: isSelected ? .semibold : .medium))
                            if isSavedResult && !isSelected {
                                Text("· Saved")
                                    .font(.system(size: 10.5, weight: increased ? .semibold : .medium))
                                    .foregroundStyle(increased ? Color.primary.opacity(0.84) : Color.secondary)
                            }
                        }
                        if !detail.isEmpty {
                            Text(detail)
                                .font(.system(size: 11))
                                .foregroundStyle(secondaryTint)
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
            .focused(focus, equals: .row(navItem))
            .suppressSystemFocusEffect()
            .accessibilityElement(children: .combine)
            .accessibilityLabel(spokenLabel)
            .accessibilityAddTraits(isSelected ? .isSelected : [])
            .modifier(CityRowAccessibilityActions(
                cityName: city.name,
                onMoveUp: onMoveUp,
                onMoveDown: onMoveDown,
                onRemove: onRemove
            ))

            if let onRemove, showRemove {
                Button(action: onRemove) {
                    Image(systemName: "minus.circle.fill")
                        .font(.system(size: 13))
                        .foregroundStyle(increased ? Color.primary.opacity(0.82) : Color.secondary.opacity(0.88))
                        .frame(width: 20, height: 20)
                        .contentShape(Circle())
                }
                .buttonStyle(.plain)
                .focused(focus, equals: .remove(city.id))
                .keyboardFocusRing(
                    isCapsule: true,
                    isFocusedOverride: isRemoveFocused,
                    demoTarget: removeDemoTarget
                )
                .frame(width: 22)
                .help("Remove \(city.name)")
                .accessibilityLabel("Remove \(city.name)")
            } else if let shortcutHint {
                ShortcutKeycap(label: shortcutHint, contrast: effectiveContrast)
            }
        }
        .padding(.horizontal, 8)
        .frame(minHeight: 42)
        .background(
            RoundedRectangle(cornerRadius: Theme.controlRadius, style: .continuous)
                .fill(rowFill)
        )
        .keyboardFocusRing(
            cornerRadius: Theme.controlRadius,
            isFocusedOverride: isRowFocused || isHighlighted,
            demoTarget: demoTarget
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
        let increased = effectiveContrast == .increased
        if isHighlighted || isRowFocused || isRowDemoFocused {
            return Theme.accent(scheme).opacity(increased ? (scheme == .dark ? 0.22 : 0.14) : (scheme == .dark ? 0.16 : 0.10))
        }
        if isHovered { return Color.primary.opacity(increased ? 0.11 : 0.07) }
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

/// Compact cached temperature, agreement dot, SF symbol, and 12-hour rain/spread preview
/// with fixed tabular columns so dots, weather symbols, temperatures, and subtitles align cleanly across rows.
private struct CityGlanceBadge: View {
    let glance: CityGlance
    let timeZone: TimeZone
    let uses24Hours: Bool
    let formatter: UnitFormatter

    @Environment(\.colorScheme) private var scheme
    @Environment(\.colorSchemeContrast) private var contrast
    @Environment(\.displayAccessibility) private var displayAccessibility

    var body: some View {
        let effectiveContrast = displayAccessibility?.resolvedContrast(contrast) ?? contrast
        let increased = effectiveContrast == .increased
        let secondaryTint: Color = increased ? Color.primary.opacity(0.80) : Color.secondary
        if let temp = glance.temperature {
            VStack(alignment: .trailing, spacing: 1.5) {
                HStack(spacing: 4) {
                    if let confidence = glance.confidence {
                        Circle()
                            .fill(Theme.color(for: confidence, scheme: scheme))
                            .frame(width: 5.5, height: 5.5)
                            .accessibilityHidden(true)
                    } else {
                        Color.clear
                            .frame(width: 5.5, height: 5.5)
                            .accessibilityHidden(true)
                    }
                    Image(systemName: glance.symbolName)
                        .font(.system(size: 11, weight: .medium))
                        .foregroundStyle(glance.isRainExpected ? Theme.rain(scheme) : secondaryTint)
                        .frame(width: 15, alignment: .center)
                        .accessibilityHidden(true)
                    Text(formatter.temperature(temp.median))
                        .font(.system(size: 13, weight: .semibold))
                        .monospacedDigit()
                        .frame(minWidth: 34, alignment: .trailing)
                }
                if let subtitle = glance.detailText(
                    timeZone: timeZone,
                    uses24Hours: uses24Hours,
                    formatter: formatter
                ) {
                    Text(subtitle.text)
                        .font(.system(size: 10, weight: subtitle.isRain ? .medium : .regular))
                        .monospacedDigit()
                        .foregroundStyle(subtitle.isRain ? Theme.rain(scheme) : secondaryTint)
                }
            }
            .opacity(glance.isStale() ? (increased ? 0.86 : 0.70) : 1.0)
            .fixedSize()
        }
    }
}

/// Quiet borderless keyboard shortcut label (`⌘0`–`⌘9`) matching native macOS menus.
private struct ShortcutKeycap: View {
    let label: String
    let contrast: ColorSchemeContrast

    var body: some View {
        Text(label)
            .font(.system(size: 10.5, weight: .medium))
            .monospacedDigit()
            .foregroundStyle(contrast == .increased ? Color.primary.opacity(0.78) : Color.secondary.opacity(0.72))
            .frame(width: 22, alignment: .trailing)
            .accessibilityHidden(true)
    }
}
