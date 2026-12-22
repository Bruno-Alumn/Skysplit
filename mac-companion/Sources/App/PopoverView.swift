// SPDX-License-Identifier: LGPL-3.0-only
import SwiftUI

/// Content of the popover: city, consensus, chart and matrix.
struct PopoverView: View {
    @ObservedObject var store: WeatherStore
    var height = Theme.popoverSize.height
    @State private var isSearching = false

    var body: some View {
        VStack(spacing: 0) {
            if isSearching || store.city == nil {
                CitySearchView(store: store, isPresented: $isSearching)
            } else {
                HeaderBar(store: store, isSearching: $isSearching)
                Divider().opacity(0.6)
                ScrollView(.vertical) {
                    VStack(spacing: 12) {
                        if let comparison = store.comparison, let summary = store.summary {
                            HeroCard(store: store, summary: summary)
                            ModelChips(store: store)
                            ChartSection(store: store, comparison: comparison)
                            MatrixSection(store: store, comparison: comparison)
                        } else {
                            StatusCard(store: store)
                            ModelChips(store: store)
                        }
                        FooterView(store: store)
                    }
                    .padding(Theme.margin)
                }
            }
        }
        .frame(width: Theme.popoverSize.width, height: height)
    }
}

// MARK: - Header

private struct HeaderBar: View {
    @ObservedObject var store: WeatherStore
    @Binding var isSearching: Bool

    var body: some View {
        HStack(spacing: 10) {
            Menu {
                Picker(selection: selectedCityID) {
                    ForEach(store.cities) { city in
                        Text(title(of: city)).tag(city.id)
                    }
                } label: {
                    EmptyView()
                }
                .pickerStyle(.inline)
                Divider()
                Button("Search for a City…") { isSearching = true }
            } label: {
                Label(store.city?.name ?? "", systemImage: "mappin.and.ellipse")
                    .font(.system(size: 14, weight: .semibold))
            }
            .menuStyle(.borderlessButton)
            .fixedSize()
            .help("Choose a city")

            Spacer(minLength: 0)

            Button {
                store.refresh(force: true)
            } label: {
                ZStack {
                    if store.isRefreshing {
                        ProgressView().controlSize(.small)
                    } else {
                        Image(systemName: "arrow.clockwise")
                            .font(.system(size: 12, weight: .semibold))
                    }
                }
                .frame(width: 18, height: 18)
            }
            .buttonStyle(.borderless)
            .disabled(store.isRefreshing)
            .help("Refresh")
            .accessibilityLabel("Refresh")

            Menu {
                Picker("Temperature", selection: $store.temperatureUnit) {
                    ForEach(TemperatureUnit.allCases, id: \.self) { unit in
                        Text(unit.symbol).tag(unit)
                    }
                }
                .pickerStyle(.inline)
                Picker("Wind", selection: $store.windUnit) {
                    ForEach(WindUnit.allCases, id: \.self) { unit in
                        Text(unit.symbol).tag(unit)
                    }
                }
                .pickerStyle(.inline)
                Divider()
                Button("Quit Skysplit") { NSApp.terminate(nil) }
            } label: {
                Text("\(store.temperatureUnit.symbol) · \(store.windUnit.symbol)")
                    .font(.system(size: 12, weight: .medium))
                    .monospacedDigit()
            }
            .menuStyle(.borderlessButton)
            .fixedSize()
            .help("Units")
        }
        .padding(.horizontal, Theme.margin)
        .frame(height: 44)
    }

    private var selectedCityID: Binding<Int> {
        Binding(
            get: { store.city?.id ?? 0 },
            set: { id in
                if let city = store.cities.first(where: { $0.id == id }) { store.select(city) }
            }
        )
    }

    /// Two cities can have the same name.
    private func title(of city: City) -> String {
        let isAmbiguous = store.cities.filter { $0.name == city.name }.count > 1
        return isAmbiguous && !city.subtitle.isEmpty ? "\(city.name), \(city.subtitle)" : city.name
    }
}

// MARK: - Nothing to show

/// Takes the place of the consensus while the first forecasts are on their way, or when none could be fetched.
private struct StatusCard: View {
    @ObservedObject var store: WeatherStore

    var body: some View {
        VStack(spacing: 10) {
            if let failure = store.failure {
                Image(systemName: "icloud.slash")
                    .font(.system(size: 26, weight: .light))
                    .foregroundStyle(.secondary)
                Text("No forecast").font(.headline)
                Text(failure.message)
                    .font(.callout)
                    .foregroundStyle(.secondary)
                    .multilineTextAlignment(.center)
                Button("Try Again") { store.refresh(force: true) }
            } else {
                ProgressView().controlSize(.small)
                Text("Asking \(WeatherModel.catalog.count) models…")
                    .font(.callout)
                    .foregroundStyle(.secondary)
            }
        }
        .frame(maxWidth: .infinity, minHeight: 170)
        .padding(Theme.margin)
        .card()
    }
}

// MARK: - Footer

private struct FooterView: View {
    @ObservedObject var store: WeatherStore

    var body: some View {
        HStack(alignment: .firstTextBaseline) {
            Text("Open-Meteo.com (CC BY 4.0) · MET Norway (CC BY 4.0)")
            Spacer(minLength: 8)
            if let updated = store.lastUpdated {
                // When it was fetched matters here, not where the city is.
                Text("Updated \(TimeLabels(timeZone: .current).time(updated))").monospacedDigit()
            }
        }
        .font(.system(size: 10))
        .foregroundStyle(.tertiary)
        .lineLimit(1)
    }
}
