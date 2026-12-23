// SPDX-License-Identifier: LGPL-3.0-only
import SwiftUI

/// Content of the popover: city, then what models say, the radar or how right models were.
struct PopoverView: View {
    @ObservedObject var store: WeatherStore
    @ObservedObject var updates: UpdateChecker
    @ObservedObject var loginItem: LoginItem
    var height = Theme.popoverSize.height
    /// Opens the window of Tailscale Sync.
    var openSync: () -> Void = {}

    var body: some View {
        VStack(spacing: 0) {
            if store.isSearching || store.city == nil {
                CitySearchView(store: store, isPresented: $store.isSearching)
            } else {
                HeaderBar(store: store, updates: updates, loginItem: loginItem, openSync: openSync)
                Divider().opacity(0.6)
                Picker("View", selection: $store.tab) {
                    ForEach(PopoverTab.allCases, id: \.self) { tab in
                        Text(tab.title).tag(tab)
                    }
                }
                .pickerStyle(.segmented)
                .labelsHidden()
                .padding(.horizontal, Theme.margin)
                .padding(.top, 10)
                .padding(.bottom, 2)
                .help("Press 1, 2 or 3 to switch")
                NoticeBar(updates: updates, loginItem: loginItem)

                switch store.tab {
                case .models:
                    ScrollView(.vertical) {
                        VStack(spacing: 12) {
                            if let comparison = store.comparison, let summary = store.summary {
                                HeroCard(store: store, summary: summary)
                                ModelChips(store: store)
                                ChartSection(store: store, comparison: comparison)
                                DailyOutlookSection(store: store)
                                RainTimelineSection(store: store)
                                MatrixSection(store: store, comparison: comparison)
                            } else {
                                StatusCard(store: store)
                                ModelChips(store: store)
                            }
                            FooterView(store: store)
                        }
                        .padding(Theme.margin)
                    }
                case .radar:
                    RadarSection(store: store, radar: store.radar)
                case .accuracy:
                    AccuracySection(store: store)
                }
            }
        }
        .frame(width: Theme.popoverSize.width, height: height)
    }
}

// MARK: - Notices

/// A line under the tabs when there is something to tell: a newer version, or the answer to "Check for Updates".
private struct NoticeBar: View {
    @ObservedObject var updates: UpdateChecker
    @ObservedObject var loginItem: LoginItem

    var body: some View {
        VStack(spacing: 6) {
            switch updates.status {
            case let .available(release):
                notice("arrow.down.circle.fill", "Skysplit \(release.version) is available", tint: Theme.brandMiddle) {
                    Button("Download") { updates.download(release) }
                        .controlSize(.small)
                        .help("Downloads the zip of the new app from GitHub")
                }
            case .checking where updates.isManualCheck:
                notice("arrow.triangle.2.circlepath", "Checking for updates…", tint: .secondary) {
                    ProgressView().controlSize(.small)
                }
            case .upToDate:
                notice("checkmark.circle.fill", upToDate, tint: .green) { EmptyView() }
            case .failed:
                notice("exclamationmark.triangle.fill", "Couldn't check for updates", tint: .orange) {
                    Button("Try Again") { Task { await updates.check() } }.controlSize(.small)
                }
            default:
                EmptyView()
            }
            if let failure = loginItem.failure {
                notice("exclamationmark.triangle.fill", failure, tint: .orange) { EmptyView() }
            }
        }
        .padding(.horizontal, Theme.margin)
        .padding(.top, updates.status == .idle && loginItem.failure == nil ? 0 : 8)
        // "You're up to date" doesn't need to stay.
        .task(id: updates.status) {
            guard updates.status == .upToDate || updates.status == .failed else { return }
            try? await Task.sleep(nanoseconds: 6_000_000_000)
            if !Task.isCancelled { updates.dismiss() }
        }
    }

    private var upToDate: String {
        updates.currentVersion.map { "You're up to date · Skysplit \($0)" } ?? "You're up to date"
    }

    private func notice<Trailing: View>(
        _ symbol: String,
        _ text: String,
        tint: Color,
        @ViewBuilder trailing: () -> Trailing
    ) -> some View {
        HStack(spacing: 7) {
            Image(systemName: symbol).foregroundStyle(tint)
            Text(text)
                .lineLimit(2)
                .fixedSize(horizontal: false, vertical: true)
            Spacer(minLength: 6)
            trailing()
        }
        .font(.system(size: 11.5, weight: .medium))
        .padding(.horizontal, 10)
        .padding(.vertical, 6)
        .frame(minHeight: 32)
        .card()
    }
}

// MARK: - Header

private struct HeaderBar: View {
    @ObservedObject var store: WeatherStore
    @ObservedObject var updates: UpdateChecker
    @ObservedObject var loginItem: LoginItem
    let openSync: () -> Void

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
                Button("Search for a City…") { store.isSearching = true }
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
            .help("Refresh (⌘R)")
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
                Toggle("Launch at Login", isOn: Binding(get: { loginItem.isEnabled }, set: { loginItem.set($0) }))
                Button("Tailscale Sync…", action: openSync)
                if let release = updates.availableRelease {
                    Button("Download Skysplit \(release.version)…") { updates.download(release) }
                }
                Button("Check for Updates…") {
                    Task { await updates.check() }
                }
                .disabled(updates.status == .checking)
                Divider()
                if let version = updates.currentVersion {
                    Text("Skysplit \(version)")
                }
                Button("Quit Skysplit") { NSApp.terminate(nil) }
            } label: {
                Text("\(store.temperatureUnit.symbol) · \(store.windUnit.symbol)")
                    .font(.system(size: 12, weight: .medium))
                    .monospacedDigit()
            }
            .menuStyle(.borderlessButton)
            .fixedSize()
            .help("Units and settings")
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
        .foregroundStyle(.secondary)
        .lineLimit(1)
    }
}
