// SPDX-License-Identifier: LGPL-3.0-only
import SwiftUI

/// Saved cities manager + Current Location + live Open-Meteo geocoding search sheet.
/// Uses native trailing checkmark for selection, renders live weather condition SF Symbols
/// alongside temperatures, and exposes EditButton() for reordering and deletion.
struct CitySearchSheet: View {
    @ObservedObject var store: IOSWeatherStore
    @Environment(\.dismiss) private var dismiss
    @Environment(\.colorScheme) private var scheme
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
                                .foregroundStyle(.secondary)
                        }
                    }
                    currentLocationSection
                    savedCitiesSection
                }
            }
            .listStyle(.insetGrouped)
            .navigationTitle("Cities")
            .navigationBarTitleDisplayMode(.inline)
            .searchable(text: $query, placement: .navigationBarDrawer(displayMode: .always), prompt: "Search city or town")
            .onAppear {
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
        .tint(IOSTheme.accent(scheme))
        .pageSheetSizing()
    }

    private var currentLocationSection: some View {
        Section {
            HStack(spacing: 12) {
                Button {
                    store.requestCurrentLocation()
                    if store.locationState != .denied {
                        dismiss()
                    }
                } label: {
                    HStack(spacing: 12) {
                        Image(systemName: store.followsLocation ? "location.fill" : "location")
                            .foregroundStyle(IOSTheme.accent(scheme))
                            .accessibilityHidden(true)
                        VStack(alignment: .leading, spacing: 2) {
                            Text("Current Location")
                                .font(.body.weight(.medium))
                                .foregroundStyle(.primary)
                            if store.locationState == .denied {
                                Text("Location access denied in Settings")
                                    .font(.caption)
                                    .foregroundStyle(.secondary)
                            } else if store.locationState == .locating {
                                Text("Locating…")
                                    .font(.caption)
                                    .foregroundStyle(.secondary)
                            } else if store.locationState == .failed {
                                Text("Couldn't determine location — tap to retry")
                                    .font(.caption)
                                    .foregroundStyle(IOSTheme.warning(scheme))
                            }
                        }
                        Spacer(minLength: 4)
                        if store.followsLocation {
                            Image(systemName: "checkmark")
                                .font(.footnote.weight(.semibold))
                                .foregroundStyle(IOSTheme.accent(scheme))
                                .accessibilityHidden(true)
                        }
                    }
                    .frame(minHeight: 44)
                    .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .accessibilityLabel(store.locationState == .denied ? "Current Location, access denied in Settings" : "Use Current Location")

                if store.locationState == .denied {
                    Button("Open Settings") {
                        IOSLocationService.openSettings()
                    }
                    .font(.caption.weight(.semibold))
                    .buttonStyle(.bordered)
                    .controlSize(.small)
                }
            }
        }
    }

    private var savedCitiesSection: some View {
        Section("Saved Cities") {
            if store.cities.isEmpty {
                VStack(alignment: .leading, spacing: 6) {
                    Text("No saved cities yet")
                        .font(.subheadline.weight(.semibold))
                        .foregroundStyle(.primary)
                    Text("Search above or pick Current Location to compare weather models side by side.")
                        .font(.footnote)
                        .foregroundStyle(.secondary)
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
        }
    }

    @ViewBuilder
    private func savedCityRowLabel(city: City, detail: String, glance: CityGlance?, isSelected: Bool) -> some View {
        let nameBlock = VStack(alignment: .leading, spacing: 2) {
            Text(city.name)
                .font(.body.weight(isSelected ? .semibold : .medium))
                .foregroundStyle(.primary)
                .multilineTextAlignment(.leading)
                .lineLimit(2)
            let subtitleText = savedCitySubtitle(detail: detail, glance: glance)
            if !subtitleText.isEmpty {
                Text(subtitleText)
                    .font(.caption)
                    .foregroundStyle(.secondary)
                    .multilineTextAlignment(.leading)
                    .lineLimit(2)
            }
        }

        let tempBlock = HStack(spacing: 8) {
            if let glance, let temp = glance.temperature {
                Image(systemName: glance.symbolName)
                    .symbolRenderingMode(.hierarchical)
                    .font(.subheadline)
                    .foregroundStyle(.secondary)
                    .accessibilityHidden(true)
                Text(store.formatter.temperature(temp.median))
                    .font(.headline.weight(.medium))
                    .monospacedDigit()
                    .foregroundStyle(.primary)
                    .frame(minWidth: 34, alignment: .trailing)
            }
            Image(systemName: "checkmark")
                .font(.footnote.weight(.semibold))
                .foregroundStyle(IOSTheme.accent(scheme))
                .frame(width: 18, alignment: .trailing)
                .opacity(isSelected ? 1 : 0)
                .accessibilityHidden(true)
        }

        if dynamicTypeSize.isAccessibilitySize {
            VStack(alignment: .leading, spacing: 4) {
                nameBlock
                tempBlock
            }
        } else {
            HStack(spacing: 12) {
                nameBlock
                Spacer(minLength: 6)
                tempBlock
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
        Section("Search Results") {
            if isSearching {
                HStack(spacing: 10) {
                    ProgressView()
                    Text("Searching…")
                        .foregroundStyle(.secondary)
                }
            } else if let searchError {
                VStack(alignment: .leading, spacing: 10) {
                    HStack(spacing: 8) {
                        Image(systemName: failureIcon(for: searchError))
                            .font(.subheadline.weight(.medium))
                            .foregroundStyle(IOSTheme.warning(scheme))
                            .accessibilityHidden(true)
                        Text(searchError == .offline ? "Search Unavailable Offline" : "Couldn't Search Cities")
                            .font(.subheadline.weight(.semibold))
                            .foregroundStyle(.primary)
                    }
                    Text(searchError.message)
                        .font(.footnote)
                        .foregroundStyle(.secondary)
                        .fixedSize(horizontal: false, vertical: true)
                    Button("Try Again") {
                        scheduleSearch(query, immediate: true)
                    }
                    .font(.footnote.weight(.semibold))
                    .buttonStyle(.bordered)
                    .controlSize(.regular)
                    .padding(.top, 2)
                    .accessibilityHint("Retry searching for \(sanitizedQuery)")
                }
                .padding(.vertical, 6)
            } else if results.isEmpty {
                VStack(alignment: .leading, spacing: 10) {
                    HStack(spacing: 8) {
                        Image(systemName: "magnifyingglass")
                            .font(.subheadline.weight(.medium))
                            .foregroundStyle(.secondary)
                            .accessibilityHidden(true)
                        Text("No results for \"\(sanitizedQuery)\"")
                            .font(.subheadline.weight(.semibold))
                            .foregroundStyle(.primary)
                    }
                    Text("Check the spelling or try a nearby larger city.")
                        .font(.footnote)
                        .foregroundStyle(.secondary)
                        .fixedSize(horizontal: false, vertical: true)
                    Button("Clear Search") {
                        query = ""
                    }
                    .font(.footnote.weight(.semibold))
                    .buttonStyle(.bordered)
                    .controlSize(.regular)
                    .padding(.top, 2)
                }
                .padding(.vertical, 6)
            } else {
                let disambiguated = City.disambiguated(results)
                ForEach(disambiguated, id: \.city.id) { entry in
                    let isAlreadySaved = store.isCitySaved(entry.city)
                    Button {
                        store.addAndSelectCity(entry.city)
                        dismiss()
                    } label: {
                        HStack(spacing: 10) {
                            VStack(alignment: .leading, spacing: 2) {
                                Text(entry.city.name)
                                    .font(.body.weight(.medium))
                                    .foregroundStyle(.primary)
                                    .multilineTextAlignment(.leading)
                                    .lineLimit(2)
                                if !entry.detail.isEmpty {
                                    Text(entry.detail)
                                        .font(.caption)
                                        .foregroundStyle(.secondary)
                                        .multilineTextAlignment(.leading)
                                        .lineLimit(2)
                                }
                            }
                            Spacer(minLength: 6)
                            if isAlreadySaved {
                                HStack(spacing: 4) {
                                    Image(systemName: "checkmark")
                                        .font(.caption2.weight(.semibold))
                                        .accessibilityHidden(true)
                                    Text("Saved")
                                        .font(.caption.weight(.medium))
                                }
                                .foregroundStyle(IOSTheme.accent(scheme))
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
