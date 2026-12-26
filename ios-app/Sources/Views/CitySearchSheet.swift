// SPDX-License-Identifier: LGPL-3.0-only
import SwiftUI

/// Saved cities manager + Current Location + live Open-Meteo geocoding search sheet.
struct CitySearchSheet: View {
    @ObservedObject var store: IOSWeatherStore
    @Environment(\.dismiss) private var dismiss
    @Environment(\.colorScheme) private var scheme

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
            Button {
                store.requestCurrentLocation()
                dismiss()
            } label: {
                HStack(spacing: 12) {
                    Image(systemName: store.followsLocation ? "location.fill" : "location")
                        .foregroundStyle(IOSTheme.accent(scheme))
                    VStack(alignment: .leading, spacing: 2) {
                        Text("Current Location")
                            .font(.system(size: 15, weight: .medium))
                            .foregroundStyle(.primary)
                        if store.locationState == .denied {
                            Text("Location access denied in Settings")
                                .font(.system(size: 12))
                                .foregroundStyle(.secondary)
                        } else if store.locationState == .locating {
                            Text("Locating…")
                                .font(.system(size: 12))
                                .foregroundStyle(.secondary)
                        }
                    }
                    Spacer()
                    if store.locationState == .denied {
                        Button("Settings") { IOSLocationService.openSettings() }
                            .font(.system(size: 12, weight: .semibold))
                    }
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
                    HStack(spacing: 12) {
                        VStack(alignment: .leading, spacing: 2) {
                            HStack(spacing: 6) {
                                Text(saved.name)
                                    .font(.system(size: 15.5, weight: isSelected ? .semibold : .medium))
                                    .foregroundStyle(.primary)
                                if isSelected {
                                    Circle()
                                        .fill(IOSTheme.accent(scheme))
                                        .frame(width: 6, height: 6)
                                }
                            }
                            if !entry.detail.isEmpty {
                                Text(entry.detail)
                                    .font(.system(size: 12))
                                    .foregroundStyle(.secondary)
                            }
                        }
                        Spacer()
                        if let glance, let temp = glance.temperature {
                            HStack(spacing: 8) {
                                if let conf = glance.confidence {
                                    Circle()
                                        .fill(IOSTheme.color(for: conf, scheme: scheme))
                                        .frame(width: 7, height: 7)
                                }
                                Text(store.formatter.temperature(temp.median))
                                    .font(.system(size: 17, weight: .medium))
                                    .monospacedDigit()
                                    .foregroundStyle(.primary)
                            }
                        }
                    }
                }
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
                                .font(.system(size: 15, weight: .medium))
                                .foregroundStyle(.primary)
                            if !entry.detail.isEmpty {
                                Text(entry.detail)
                                    .font(.system(size: 12))
                                    .foregroundStyle(.secondary)
                            }
                        }
                    }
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
