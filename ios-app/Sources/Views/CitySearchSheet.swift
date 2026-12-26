// SPDX-License-Identifier: LGPL-3.0-only
import SwiftUI

/// Saved cities manager + Current Location + live Open-Meteo geocoding search sheet.
struct CitySearchSheet: View {
    @ObservedObject var store: IOSWeatherStore
    @Environment(\.dismiss) private var dismiss
    @Environment(\.colorScheme) private var scheme
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize

    @State private var query = ""
    @State private var results: [City] = []
    @State private var isSearching = false
    @State private var searchError: FetchFailure?
    @State private var searchTask: Task<Void, Never>?

    var body: some View {
        NavigationStack {
            List {
                if query.trimmingCharacters(in: .whitespacesAndNewlines).count >= 2 {
                    searchResultsSection
                } else {
                    currentLocationSection
                    savedCitiesSection
                }
            }
            .listStyle(.insetGrouped)
            .navigationTitle("Cities")
            .navigationBarTitleDisplayMode(.inline)
            .searchable(text: $query, placement: .navigationBarDrawer(displayMode: .always), prompt: "Search city or town")
            .onChange(of: query) { _, next in
                scheduleSearch(next)
            }
            .onDisappear {
                searchTask?.cancel()
            }
            .toolbar {
                ToolbarItem(placement: .topBarTrailing) {
                    Button("Done") { dismiss() }
                        .fontWeight(.semibold)
                }
            }
        }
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
                            }
                        }
                        Spacer(minLength: 4)
                    }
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
            let disambiguated = City.disambiguatedSaved(store.cities)
            ForEach(disambiguated, id: \.city.id) { entry in
                let saved = entry.city
                let glance = store.cityGlances[saved.id]
                let isSelected = store.city?.id == saved.id

                Button {
                    store.select(saved)
                    dismiss()
                } label: {
                    savedCityRowLabel(city: saved, detail: entry.detail, glance: glance, isSelected: isSelected)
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

    @ViewBuilder
    private func savedCityRowLabel(city: City, detail: String, glance: CityGlance?, isSelected: Bool) -> some View {
        let nameBlock = VStack(alignment: .leading, spacing: 2) {
            HStack(spacing: 6) {
                Text(city.name)
                    .font(.body.weight(isSelected ? .semibold : .medium))
                    .foregroundStyle(.primary)
                if isSelected {
                    Circle()
                        .fill(IOSTheme.accent(scheme))
                        .frame(width: 6, height: 6)
                        .accessibilityHidden(true)
                }
            }
            if !detail.isEmpty {
                Text(detail)
                    .font(.caption)
                    .foregroundStyle(.secondary)
            }
        }

        let tempBlock = Group {
            if let glance, let temp = glance.temperature {
                HStack(spacing: 8) {
                    if let conf = glance.confidence {
                        Circle()
                            .fill(IOSTheme.color(for: conf, scheme: scheme))
                            .frame(width: 7, height: 7)
                            .accessibilityHidden(true)
                    }
                    Text(store.formatter.temperature(temp.median))
                        .font(.headline.weight(.medium))
                        .monospacedDigit()
                        .foregroundStyle(.primary)
                }
            }
        }

        if dynamicTypeSize.isAccessibilitySize {
            VStack(alignment: .leading, spacing: 4) {
                nameBlock
                tempBlock
            }
        } else {
            HStack(spacing: 12) {
                nameBlock
                Spacer()
                tempBlock
            }
        }
    }

    private func savedCityAccessibilityLabel(city: City, detail: String, glance: CityGlance?) -> String {
        var parts = [city.name]
        if !detail.isEmpty { parts.append(detail) }
        if let glance, let temp = glance.temperature {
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
                Text(searchError.message)
                    .foregroundStyle(.secondary)
            } else if results.isEmpty {
                Text("No matching cities found.")
                    .foregroundStyle(.secondary)
            } else {
                let disambiguated = City.disambiguated(results)
                ForEach(disambiguated, id: \.city.id) { entry in
                    Button {
                        store.addAndSelectCity(entry.city)
                        dismiss()
                    } label: {
                        VStack(alignment: .leading, spacing: 2) {
                            Text(entry.city.name)
                                .font(.body.weight(.medium))
                                .foregroundStyle(.primary)
                            if !entry.detail.isEmpty {
                                Text(entry.detail)
                                    .font(.caption)
                                    .foregroundStyle(.secondary)
                            }
                        }
                    }
                    .accessibilityElement(children: .combine)
                }
            }
        }
    }

    private func scheduleSearch(_ text: String) {
        searchTask?.cancel()
        let trimmed = text.trimmingCharacters(in: .whitespacesAndNewlines)
        guard trimmed.count >= 2 else {
            results = []
            searchError = nil
            isSearching = false
            return
        }
        isSearching = true
        searchError = nil
        searchTask = Task {
            try? await Task.sleep(nanoseconds: 250_000_000)
            guard !Task.isCancelled else { return }
            let outcome = await store.searchCities(trimmed)
            guard !Task.isCancelled else { return }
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
