// SPDX-License-Identifier: LGPL-3.0-only
import SwiftUI

/// Saved cities manager + Current Location + live Open-Meteo geocoding search sheet.
/// Uses native trailing checkmark for selection, renders live weather condition SF Symbols
/// alongside temperatures, and exposes EditButton() for reordering and deletion.
struct CitySearchSheet: View {
    @ObservedObject var store: IOSWeatherStore
    @Environment(\.dismiss) private var dismiss
    @Environment(\.colorScheme) private var scheme
    @Environment(\.effectiveContrast) private var contrast
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize

    @State private var query: String
    @State private var results: [City] = []
    @State private var isSearching = false
    @State private var searchError: FetchFailure?
    @State private var searchTask: Task<Void, Never>?
    @State private var searchTracker = SearchGenerationTracker()

    init(store: IOSWeatherStore, initialQuery: String = "") {
        self.store = store
        _query = State(initialValue: initialQuery)
    }

    private var sanitizedQuery: String {
        ForecastAPI.sanitizeGeocodingQuery(query)
    }

    private var matchingSavedCities: [City] {
        guard !sanitizedQuery.isEmpty else { return [] }
        return store.cities.filter { $0.matchesSearchQuery(sanitizedQuery) }
    }

    var body: some View {
        NavigationStack {
            List {
                if sanitizedQuery.count >= 2 {
                    searchResultsSection
                    if searchError != nil {
                        offlineSavedMatchesSection
                    }
                } else {
                    if sanitizedQuery.count == 1 {
                        Section {
                            Text("Type at least 2 characters to search worldwide cities.")
                                .font(.footnote)
                                .monospacedDigit()
                                .foregroundStyle(IOSTheme.secondaryInk(scheme, contrast: contrast))
                                .fixedSize(horizontal: false, vertical: true)
                        }
                    }
                    currentLocationSection
                    savedCitiesSection
                }
            }
            .listStyle(.insetGrouped)
            .listRowSeparatorTint(contrast == .increased ? IOSTheme.hairline(scheme, contrast: contrast) : nil)
            .navigationTitle("Cities")
            .navigationBarTitleDisplayMode(.inline)
            .searchable(text: $query, placement: .navigationBarDrawer(displayMode: .always), prompt: "Search city or town")
            .onAppear {
                store.refreshCityGlances()
                if !query.isEmpty {
                    scheduleSearch(query, immediate: true)
                }
            }
            .onChange(of: query) { _, next in
                scheduleSearch(next)
            }
            .onDisappear {
                searchTask?.cancel()
                searchTask = nil
                _ = searchTracker.begin()
            }
            .toolbar {
                ToolbarItem(placement: .topBarLeading) {
                    if !store.cities.isEmpty && sanitizedQuery.count < 2 {
                        EditButton()
                    }
                }
                ToolbarItem(placement: .topBarTrailing) {
                    Button("Done") { dismiss() }
                        .fontWeight(.semibold)
                }
            }
        }
        .tint(IOSTheme.accent(scheme, contrast: contrast))
        .pageSheetSizing()
    }

    private var currentLocationSection: some View {
        let secondaryInk = IOSTheme.secondaryInk(scheme, contrast: contrast)
        let accent = IOSTheme.accent(scheme, contrast: contrast)
        let locationButton = Button {
            store.requestCurrentLocation()
            if store.locationState != .denied {
                dismiss()
            }
        } label: {
            HStack(alignment: dynamicTypeSize.isAccessibilitySize ? .firstTextBaseline : .center, spacing: 12) {
                Image(systemName: store.followsLocation ? "location.fill" : "location")
                    .foregroundStyle(accent)
                    .accessibilityHidden(true)
                VStack(alignment: .leading, spacing: 2) {
                    Text("Current Location")
                        .font(.body.weight(.medium))
                        .foregroundStyle(.primary)
                        .fixedSize(horizontal: false, vertical: true)
                    if store.locationState == .denied {
                        Text("Location access denied in Settings")
                            .font(.caption)
                            .foregroundStyle(secondaryInk)
                            .fixedSize(horizontal: false, vertical: true)
                    } else if store.locationState == .locating {
                        Text("Locating…")
                            .font(.caption)
                            .foregroundStyle(secondaryInk)
                    } else if store.locationState == .failed {
                        Text("Couldn't determine location — tap to retry")
                            .font(.caption)
                            .foregroundStyle(IOSTheme.warning(scheme, contrast: contrast))
                            .fixedSize(horizontal: false, vertical: true)
                    }
                }
                Spacer(minLength: 4)
                if store.followsLocation {
                    Image(systemName: "checkmark")
                        .font(.footnote.weight(.semibold))
                        .foregroundStyle(accent)
                        .accessibilityHidden(true)
                }
            }
            .frame(minHeight: 44)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityLabel(store.locationState == .denied ? "Current Location, access denied in Settings" : "Use Current Location")

        let openSettingsButton = Button {
            IOSLocationService.openSettings()
        } label: {
            Text("Open Settings")
                .font(.footnote.weight(.semibold))
                .frame(maxWidth: dynamicTypeSize.isAccessibilitySize ? .infinity : nil, minHeight: 30)
        }
        .buttonStyle(.bordered)
        .controlSize(.regular)
        .contrastBorderedControl()
        .frame(minHeight: 44)

        return Section {
            if store.locationState == .denied && dynamicTypeSize.isAccessibilitySize {
                VStack(alignment: .leading, spacing: 10) {
                    locationButton
                    openSettingsButton
                }
                .padding(.vertical, 2)
            } else {
                HStack(spacing: 12) {
                    locationButton
                    if store.locationState == .denied {
                        openSettingsButton
                    }
                }
            }
        }
        .listRowSeparatorTint(contrast == .increased ? IOSTheme.hairline(scheme, contrast: contrast) : nil)
    }

    private var savedCitiesSection: some View {
        let secondaryInk = IOSTheme.secondaryInk(scheme, contrast: contrast)
        return Section("Saved Cities") {
            if store.cities.isEmpty {
                VStack(alignment: .leading, spacing: 6) {
                    Text("No saved cities yet")
                        .font(.subheadline.weight(.semibold))
                        .foregroundStyle(.primary)
                        .fixedSize(horizontal: false, vertical: true)
                    Text("Search above, or use Current Location.")
                        .font(.footnote)
                        .foregroundStyle(secondaryInk)
                        .fixedSize(horizontal: false, vertical: true)
                }
                .padding(.vertical, 6)
                .accessibilityElement(children: .combine)
            } else {
                let disambiguated = City.disambiguatedSaved(store.cities)
                ForEach(disambiguated, id: \.city.id) { entry in
                    let saved = entry.city
                    let glance = store.cityGlances[saved.id]
                    let isSelected = store.city?.id == saved.id && store.city?.isCurrentLocation != true

                    Button {
                        store.select(saved)
                        dismiss()
                    } label: {
                        savedCityRowLabel(city: saved, detail: entry.detail, glance: glance, isSelected: isSelected)
                            .frame(minHeight: 44)
                            .contentShape(Rectangle())
                    }
                    .buttonStyle(.plain)
                    .accessibilityElement(children: .ignore)
                    .accessibilityLabel(savedCityAccessibilityLabel(city: saved, detail: entry.detail, glance: glance))
                    .accessibilityAddTraits(isSelected ? .isSelected : [])
                }
                .onDelete { offsets in
                    for index in offsets {
                        if store.cities.indices.contains(index) {
                            store.removeCity(store.cities[index])
                        }
                    }
                }
                .onMove { source, dest in
                    store.moveCities(from: source, to: dest)
                }
            }
        }
        .listRowSeparatorTint(contrast == .increased ? IOSTheme.hairline(scheme, contrast: contrast) : nil)
    }

    @ViewBuilder
    private var offlineSavedMatchesSection: some View {
        let localMatches = City.disambiguatedSaved(matchingSavedCities)
        if !localMatches.isEmpty {
            Section("Saved Matches") {
                ForEach(localMatches, id: \.city.id) { entry in
                    let saved = entry.city
                    let glance = store.cityGlances[saved.id]
                    let isSelected = store.city?.id == saved.id && store.city?.isCurrentLocation != true
                    Button {
                        store.select(saved)
                        dismiss()
                    } label: {
                        savedCityRowLabel(city: saved, detail: entry.detail, glance: glance, isSelected: isSelected)
                            .frame(minHeight: 44)
                            .contentShape(Rectangle())
                    }
                    .buttonStyle(.plain)
                    .accessibilityElement(children: .ignore)
                    .accessibilityLabel(savedCityAccessibilityLabel(city: saved, detail: entry.detail, glance: glance))
                    .accessibilityAddTraits(isSelected ? .isSelected : [])
                }
            }
            .listRowSeparatorTint(contrast == .increased ? IOSTheme.hairline(scheme, contrast: contrast) : nil)
        }
    }

    @ViewBuilder
    private func savedCityRowLabel(city: City, detail: String, glance: CityGlance?, isSelected: Bool) -> some View {
        let secondaryInk = IOSTheme.secondaryInk(scheme, contrast: contrast)
        let accent = IOSTheme.accent(scheme, contrast: contrast)
        let nameBlock = VStack(alignment: .leading, spacing: 2) {
            Text(city.name)
                .font(.body.weight(isSelected ? .semibold : .medium))
                .foregroundStyle(.primary)
                .multilineTextAlignment(.leading)
                .lineLimit(dynamicTypeSize.isAccessibilitySize ? nil : 2)
                .fixedSize(horizontal: false, vertical: true)
            let subtitleText = savedCitySubtitle(detail: detail, glance: glance)
            if !subtitleText.isEmpty {
                Text(subtitleText)
                    .font(.caption)
                    .foregroundStyle(secondaryInk)
                    .multilineTextAlignment(.leading)
                    .lineLimit(dynamicTypeSize.isAccessibilitySize ? nil : 2)
                    .fixedSize(horizontal: false, vertical: true)
            }
        }

        if dynamicTypeSize.isAccessibilitySize {
            VStack(alignment: .leading, spacing: 6) {
                nameBlock
                HStack(alignment: .center, spacing: 10) {
                    if let glance, let temp = glance.temperature {
                        Image(systemName: glance.symbolName)
                            .symbolRenderingMode(.hierarchical)
                            .font(.subheadline)
                            .foregroundStyle(secondaryInk)
                            .accessibilityHidden(true)
                        Text(store.formatter.temperature(temp.median))
                            .font(.headline.weight(.medium))
                            .monospacedDigit()
                            .foregroundStyle(.primary)
                    }
                    Spacer(minLength: 10)
                    if isSelected {
                        Image(systemName: "checkmark")
                            .font(.subheadline.weight(.semibold))
                            .foregroundStyle(accent)
                            .accessibilityHidden(true)
                    }
                }
            }
            .padding(.vertical, 2)
        } else {
            HStack(spacing: 12) {
                nameBlock
                Spacer(minLength: 6)
                HStack(spacing: 8) {
                    if let glance, let temp = glance.temperature {
                        Image(systemName: glance.symbolName)
                            .symbolRenderingMode(.hierarchical)
                            .font(.subheadline)
                            .foregroundStyle(secondaryInk)
                            .accessibilityHidden(true)
                        Text(store.formatter.temperature(temp.median))
                            .font(.headline.weight(.medium))
                            .monospacedDigit()
                            .foregroundStyle(.primary)
                            .frame(minWidth: 34, alignment: .trailing)
                    }
                    Image(systemName: "checkmark")
                        .font(.footnote.weight(.semibold))
                        .foregroundStyle(accent)
                        .frame(width: 18, alignment: .trailing)
                        .opacity(isSelected ? 1 : 0)
                        .accessibilityHidden(true)
                }
            }
        }
    }

    private func savedCitySubtitle(detail: String, glance: CityGlance?) -> String {
        var parts: [String] = []
        if !detail.isEmpty {
            parts.append(detail)
        }
        if let glance, let conf = glance.confidence {
            parts.append("\(conf.label) agreement")
        }
        return parts.joined(separator: " · ")
    }

    private func savedCityAccessibilityLabel(city: City, detail: String, glance: CityGlance?) -> String {
        var parts = [city.name]
        if !detail.isEmpty { parts.append(detail) }
        if let glance, let temp = glance.temperature {
            parts.append(IOSTheme.conditionLabel(for: glance.symbolName))
            parts.append(store.formatter.temperature(temp.median))
            if let conf = glance.confidence {
                parts.append("\(conf.label) agreement")
            }
        }
        return parts.joined(separator: ", ")
    }

    private var searchResultsSection: some View {
        let secondaryInk = IOSTheme.secondaryInk(scheme, contrast: contrast)
        let accent = IOSTheme.accent(scheme, contrast: contrast)

        return Section("Search Results") {
            if isSearching {
                HStack(spacing: 10) {
                    ProgressView()
                    Text("Searching…")
                        .foregroundStyle(secondaryInk)
                }
            } else if let searchError {
                VStack(alignment: .leading, spacing: 10) {
                    HStack(alignment: .firstTextBaseline, spacing: 8) {
                        Image(systemName: failureIcon(for: searchError))
                            .font(.subheadline.weight(.medium))
                            .foregroundStyle(IOSTheme.warning(scheme, contrast: contrast))
                            .accessibilityHidden(true)
                        Text(searchError == .offline ? "Search Unavailable Offline" : "Couldn't Search Cities")
                            .font(.subheadline.weight(.semibold))
                            .foregroundStyle(.primary)
                            .fixedSize(horizontal: false, vertical: true)
                    }
                    Text(searchError.message)
                        .font(.footnote)
                        .foregroundStyle(secondaryInk)
                        .fixedSize(horizontal: false, vertical: true)
                    Button {
                        scheduleSearch(query, immediate: true)
                    } label: {
                        Text("Try Again")
                            .font(.footnote.weight(.semibold))
                            .frame(minWidth: 44, minHeight: 30)
                    }
                    .buttonStyle(.bordered)
                    .controlSize(.regular)
                    .contrastBorderedControl()
                    .frame(minHeight: 44)
                    .padding(.top, 2)
                    .accessibilityHint("Retry searching for \(sanitizedQuery)")
                }
                .padding(.vertical, 6)
            } else if results.isEmpty {
                VStack(alignment: .leading, spacing: 10) {
                    HStack(alignment: .firstTextBaseline, spacing: 8) {
                        Image(systemName: "magnifyingglass")
                            .font(.subheadline.weight(.medium))
                            .foregroundStyle(secondaryInk)
                            .accessibilityHidden(true)
                        Text("No results for \"\(sanitizedQuery)\"")
                            .font(.subheadline.weight(.semibold))
                            .foregroundStyle(.primary)
                            .fixedSize(horizontal: false, vertical: true)
                    }
                    Text("Check the spelling or try a nearby larger city.")
                        .font(.footnote)
                        .foregroundStyle(secondaryInk)
                        .fixedSize(horizontal: false, vertical: true)
                    Button {
                        query = ""
                    } label: {
                        Text("Clear Search")
                            .font(.footnote.weight(.semibold))
                            .frame(minWidth: 44, minHeight: 30)
                    }
                    .buttonStyle(.bordered)
                    .controlSize(.regular)
                    .contrastBorderedControl()
                    .frame(minHeight: 44)
                    .padding(.top, 2)
                }
                .padding(.vertical, 6)
            } else {
                let disambiguated = City.disambiguated(results)
                ForEach(disambiguated, id: \.city.id) { entry in
                    let isAlreadySaved = store.isCitySaved(entry.city)
                    let savedBadge = HStack(spacing: 4) {
                        Image(systemName: "checkmark")
                            .font(.caption2.weight(.semibold))
                            .accessibilityHidden(true)
                        Text("Saved")
                            .font(.caption.weight(.semibold))
                    }
                    .foregroundStyle(accent)
                    .padding(.horizontal, contrast == .increased ? 9 : 0)
                    .padding(.vertical, contrast == .increased ? 3 : 0)
                    .background(
                        Capsule()
                            .fill(contrast == .increased ? accent.opacity(scheme == .dark ? 0.18 : 0.10) : Color.clear)
                    )
                    .overlay(
                        Capsule()
                            .strokeBorder(contrast == .increased ? accent : Color.clear, lineWidth: 1)
                    )

                    let nameAndDetail = VStack(alignment: .leading, spacing: 2) {
                        Text(entry.city.name)
                            .font(.body.weight(.medium))
                            .foregroundStyle(.primary)
                            .multilineTextAlignment(.leading)
                            .lineLimit(dynamicTypeSize.isAccessibilitySize ? nil : 2)
                            .fixedSize(horizontal: false, vertical: true)
                        if !entry.detail.isEmpty {
                            Text(entry.detail)
                                .font(.caption)
                                .foregroundStyle(secondaryInk)
                                .multilineTextAlignment(.leading)
                                .lineLimit(dynamicTypeSize.isAccessibilitySize ? nil : 2)
                                .fixedSize(horizontal: false, vertical: true)
                        }
                    }

                    Button {
                        store.addAndSelectCity(entry.city)
                        dismiss()
                    } label: {
                        Group {
                            if dynamicTypeSize.isAccessibilitySize {
                                VStack(alignment: .leading, spacing: 6) {
                                    nameAndDetail
                                    if isAlreadySaved {
                                        savedBadge
                                    }
                                }
                                .padding(.vertical, 2)
                            } else {
                                HStack(spacing: 10) {
                                    nameAndDetail
                                    Spacer(minLength: 6)
                                    if isAlreadySaved {
                                        savedBadge
                                    }
                                }
                            }
                        }
                        .frame(maxWidth: .infinity, minHeight: 44, alignment: .leading)
                        .contentShape(Rectangle())
                    }
                    .buttonStyle(.plain)
                    .accessibilityElement(children: .ignore)
                    .accessibilityLabel(searchResultAccessibilityLabel(city: entry.city, detail: entry.detail, isSaved: isAlreadySaved))
                }
            }
        }
        .listRowSeparatorTint(contrast == .increased ? IOSTheme.hairline(scheme, contrast: contrast) : nil)
    }

    private func searchResultAccessibilityLabel(city: City, detail: String, isSaved: Bool) -> String {
        var parts = [city.name]
        if !detail.isEmpty { parts.append(detail) }
        if isSaved { parts.append("already saved") }
        return parts.joined(separator: ", ")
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

    private func scheduleSearch(_ text: String, immediate: Bool = false) {
        searchTask?.cancel()
        let generation = searchTracker.begin()
        let cleaned = ForecastAPI.sanitizeGeocodingQuery(text)
        guard cleaned.count >= 2 else {
            results = []
            searchError = nil
            isSearching = false
            return
        }
        isSearching = true
        searchError = nil
        searchTask = Task {
            if !immediate {
                try? await Task.sleep(nanoseconds: 250_000_000)
            }
            guard !Task.isCancelled, searchTracker.isCurrent(generation) else { return }
            guard let outcome = await store.searchCitiesCancellable(cleaned) else { return }
            guard !Task.isCancelled, searchTracker.isCurrent(generation) else { return }
            isSearching = false
            switch outcome {
            case let .success(matches):
                results = matches
                searchError = nil
            case let .failure(err):
                results = []
                searchError = err
            }
        }
    }
}
