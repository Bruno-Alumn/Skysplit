// SPDX-License-Identifier: LGPL-3.0-only
import SwiftUI

/// Finds a city by name, and manages the saved ones. Also what a first launch shows when no city could be guessed.
struct CitySearchView: View {
    @ObservedObject var store: WeatherStore
    @Binding var isPresented: Bool

    private enum Phase: Equatable {
        case idle
        case searching
        case results([City])
        case failed(FetchFailure)
    }

    @State private var query: String
    @State private var phase = Phase.idle
    @FocusState private var isFocused: Bool
    @Environment(\.colorScheme) private var scheme
    @Environment(\.colorSchemeContrast) private var contrast

    init(store: WeatherStore, isPresented: Binding<Bool>, query: String = "") {
        self.store = store
        _isPresented = isPresented
        _query = State(initialValue: query)
    }

    var body: some View {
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
                        .onSubmit(pickFirst)
                    if phase == .searching {
                        ProgressView().controlSize(.small)
                    } else if !query.isEmpty {
                        Button {
                            query = ""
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
                        .strokeBorder(Theme.border(scheme, contrast: contrast), lineWidth: 0.5)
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
                .fill(Theme.border(scheme, contrast: contrast))
                .frame(height: 0.5)

            ScrollView(.vertical) {
                VStack(alignment: .leading, spacing: 2) {
                    content
                }
                .padding(8)
            }
        }
        .task(id: query) { await search() }
        .task {
            // The popover becomes the key window a moment after it shows up.
            try? await Task.sleep(nanoseconds: 150_000_000)
            isFocused = true
        }
    }

    @ViewBuilder
    private var content: some View {
        switch phase {
        case let .results(cities) where cities.isEmpty:
            message("No city matches \"\(trimmedQuery)\".")
        case let .results(cities):
            let items = City.disambiguated(cities)
            ForEach(items, id: \.city.id) { item in
                CityRow(city: item.city, detail: item.detail, isSelected: false, onRemove: nil) {
                    pick(item.city)
                }
            }
        case let .failed(failure):
            message(failure.message)
        case .idle, .searching:
            CurrentLocationRow(isSelected: store.city?.isCurrentLocation == true) {
                store.useCurrentLocation()
                isPresented = false
            }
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
                ForEach(store.cities) { city in
                    CityRow(
                        city: city,
                        detail: city.subtitle,
                        isSelected: city.id == store.city?.id,
                        onRemove: store.cities.count > 1 ? { store.remove(city) } : nil
                    ) {
                        pick(city)
                    }
                }
            }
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

    private func pickFirst() {
        if case let .results(cities) = phase, let first = City.disambiguated(cities).first?.city {
            pick(first)
        }
    }

    /// Runs again each time the text changes, the previous run being cancelled.
    private func search() async {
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
    let isSelected: Bool
    let onPick: () -> Void

    @Environment(\.colorScheme) private var scheme
    @State private var isHovered = false

    var body: some View {
        Button(action: onPick) {
            HStack(spacing: 8) {
                Image(systemName: isSelected ? "checkmark" : "location.fill")
                    .font(.system(size: 11, weight: .semibold))
                    .foregroundStyle(Theme.accent(scheme))
                    .frame(width: 16)
                Text("Use my current location").font(.system(size: 13, weight: .medium))
                Spacer(minLength: 0)
            }
            .padding(.horizontal, 8)
            .frame(height: 38)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .background(
            RoundedRectangle(cornerRadius: 8, style: .continuous)
                .fill(Color.primary.opacity(isHovered ? 0.07 : 0))
        )
        .onHover { isHovered = $0 }
    }
}

private struct CityRow: View {
    let city: City
    let detail: String
    let isSelected: Bool
    /// Nil when the city can't be removed.
    let onRemove: (() -> Void)?
    let onPick: () -> Void

    @Environment(\.colorScheme) private var scheme
    @State private var isHovered = false

    var body: some View {
        HStack(spacing: 8) {
            Button(action: onPick) {
                HStack(spacing: 8) {
                    Image(systemName: isSelected ? "checkmark" : "mappin")
                        .font(.system(size: 11, weight: .semibold))
                        .foregroundStyle(isSelected ? Theme.accent(scheme) : Color.secondary)
                        .frame(width: 16)
                    VStack(alignment: .leading, spacing: 1) {
                        Text(city.name).font(.system(size: 13, weight: .medium))
                        if !detail.isEmpty {
                            Text(detail)
                                .font(.system(size: 11))
                                .foregroundStyle(.secondary)
                        }
                    }
                    Spacer(minLength: 0)
                }
                .lineLimit(1)
                .contentShape(Rectangle())
            }
            .buttonStyle(.plain)

            if let onRemove {
                Button(action: onRemove) {
                    Image(systemName: "minus.circle.fill")
                        .foregroundStyle(.secondary)
                        .opacity(isHovered ? 0.9 : 0.25)
                }
                .buttonStyle(.plain)
                .help("Remove \(city.name)")
                .accessibilityLabel("Remove \(city.name)")
            }
        }
        .padding(.horizontal, 8)
        .frame(height: 40)
        .background(
            RoundedRectangle(cornerRadius: 8, style: .continuous)
                .fill(Color.primary.opacity(isHovered ? 0.07 : 0))
        )
        .contextMenu {
            if let onRemove {
                Button("Remove \(city.name)", role: .destructive, action: onRemove)
            }
        }
        .onHover { isHovered = $0 }
    }
}
