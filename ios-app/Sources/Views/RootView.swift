// SPDX-License-Identifier: LGPL-3.0-only
import SwiftUI

/// Adaptive root view:
/// - iPhone (`compact` horizontal size class): minimalist top city header + bottom thumb-reachable tab bar (`Models`, `Radar`, `Accuracy`) + native sheets.
/// - iPadOS (`regular` horizontal size class): 2-pane `NavigationSplitView` with saved cities & glances sidebar + spacious detail workspace.
struct RootView: View {
    @ObservedObject var store: IOSWeatherStore
    @ObservedObject var sync: IOSTailscaleSyncService

    @Environment(\.horizontalSizeClass) private var sizeClass
    @Environment(\.colorScheme) private var scheme
    @Environment(\.colorSchemeContrast) private var contrast

    @State private var showCitiesSheet = false
    @State private var showSettingsSheet = false
    @State private var showShareSheet = false
    @State private var splitVisibility: NavigationSplitViewVisibility = .all

    private var isRegular: Bool { sizeClass == .regular }

    var body: some View {
        Group {
            if isRegular {
                iPadLayout
            } else {
                iPhoneLayout
            }
        }
        .sheet(isPresented: $showCitiesSheet) {
            CitySearchSheet(store: store)
        }
        .sheet(isPresented: $showSettingsSheet) {
            SettingsSyncSheet(store: store, sync: sync)
        }
        .sheet(isPresented: $showShareSheet) {
            IOSShareSheet(items: [store.shareSummaryText()])
        }
    }

    // MARK: - iPhone Adaptive Layout (Compact)

    private var iPhoneLayout: some View {
        VStack(spacing: 0) {
            compactTopBar
            HairlineDivider()

            Group {
                switch store.tab {
                case .models:
                    ModelsView(store: store, isRegularWidth: false)
                case .radar:
                    RadarView(store: store, radar: store.radar, isRegularWidth: false)
                case .accuracy:
                    AccuracyView(store: store, isRegularWidth: false)
                }
            }
            .frame(maxWidth: .infinity, maxHeight: .infinity)

            HairlineDivider()
            compactBottomTabBar
        }
        .background(IOSTheme.background(scheme).ignoresSafeArea())
    }

    private var compactTopBar: some View {
        HStack(spacing: 10) {
            Button {
                showCitiesSheet = true
            } label: {
                HStack(spacing: 6) {
                    if store.followsLocation {
                        Image(systemName: "location.fill")
                            .font(.system(size: 12))
                            .foregroundStyle(IOSTheme.accent(scheme))
                    }
                    Text(store.city?.name ?? "Choose City")
                        .font(.system(size: 18, weight: .semibold))
                        .foregroundStyle(.primary)
                        .lineLimit(1)
                    Image(systemName: "chevron.down")
                        .font(.system(size: 11, weight: .semibold))
                        .foregroundStyle(.secondary)
                }
                .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .accessibilityLabel("Active city \(store.city?.name ?? "none"). Tap to switch cities.")

            Spacer()

            if store.isOffline {
                Text("Offline")
                    .font(.system(size: 11, weight: .semibold))
                    .foregroundStyle(IOSTheme.warning(scheme))
            }

            Button {
                showShareSheet = true
            } label: {
                Image(systemName: "square.and.arrow.up")
                    .font(.system(size: 16, weight: .medium))
                    .foregroundStyle(.primary)
                    .frame(width: 34, height: 34)
            }
            .buttonStyle(.plain)
            .accessibilityLabel("Share forecast")

            Button {
                showSettingsSheet = true
            } label: {
                Image(systemName: "slider.horizontal.3")
                    .font(.system(size: 16, weight: .medium))
                    .foregroundStyle(.primary)
                    .frame(width: 34, height: 34)
            }
            .buttonStyle(.plain)
            .accessibilityLabel("Settings and Tailscale Sync")
        }
        .padding(.horizontal, IOSTheme.horizontalPadding)
        .padding(.vertical, 10)
        .background(IOSTheme.background(scheme))
    }

    private var compactBottomTabBar: some View {
        HStack(spacing: 0) {
            tabButton(.models, title: "Models", symbol: "chart.xyaxis.line")
            tabButton(.radar, title: "Radar", symbol: "dot.radiowaves.left.and.right")
            tabButton(.accuracy, title: "Accuracy", symbol: "checkmark.seal")
        }
        .padding(.top, 8)
        .padding(.bottom, 6)
        .background(IOSTheme.background(scheme))
    }

    private func tabButton(_ tab: PopoverTab, title: String, symbol: String) -> some View {
        let isSelected = store.tab == tab
        return Button {
            store.tab = tab
        } label: {
            VStack(spacing: 4) {
                Image(systemName: symbol)
                    .font(.system(size: 18, weight: isSelected ? .semibold : .regular))
                Text(title)
                    .font(.system(size: 10.5, weight: isSelected ? .semibold : .medium))
            }
            .foregroundStyle(isSelected ? IOSTheme.accent(scheme) : .secondary)
            .frame(maxWidth: .infinity)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityLabel("\(title) tab")
        .accessibilityAddTraits(isSelected ? .isSelected : [])
    }

    // MARK: - iPadOS Adaptive Layout (Regular 2-Pane Split)

    private var iPadLayout: some View {
        NavigationSplitView(columnVisibility: $splitVisibility) {
            iPadSidebar
        } detail: {
            VStack(spacing: 0) {
                iPadDetailHeader
                HairlineDivider()
                Group {
                    switch store.tab {
                    case .models:
                        ModelsView(store: store, isRegularWidth: true)
                    case .radar:
                        RadarView(store: store, radar: store.radar, isRegularWidth: true)
                    case .accuracy:
                        AccuracyView(store: store, isRegularWidth: true)
                    }
                }
                .frame(maxWidth: .infinity, maxHeight: .infinity)
            }
            .background(IOSTheme.background(scheme))
        }
        .navigationSplitViewStyle(.balanced)
    }

    private var iPadSidebar: some View {
        VStack(spacing: 0) {
            HStack {
                Text("Skysplit")
                    .font(.system(size: 20, weight: .semibold))
                Spacer()
                Button {
                    showCitiesSheet = true
                } label: {
                    Image(systemName: "plus")
                        .font(.system(size: 15, weight: .semibold))
                        .frame(width: 30, height: 30)
                        .background(Circle().fill(IOSTheme.subtleFill(scheme)))
                }
                .buttonStyle(.plain)
                .accessibilityLabel("Add city")
            }
            .padding(.horizontal, 18)
            .padding(.top, 16)
            .padding(.bottom, 12)

            HairlineDivider()

            ScrollView {
                VStack(spacing: 4) {
                    let disambiguated = City.disambiguatedSaved(store.cities)
                    ForEach(disambiguated, id: \.city.id) { entry in
                        let saved = entry.city
                        let glance = store.cityGlances[saved.id]
                        let isSelected = store.city?.id == saved.id

                        Button {
                            store.select(saved)
                        } label: {
                            HStack(spacing: 10) {
                                VStack(alignment: .leading, spacing: 2) {
                                    Text(saved.name)
                                        .font(.system(size: 15, weight: isSelected ? .semibold : .medium))
                                        .foregroundStyle(.primary)
                                        .lineLimit(1)
                                    if !entry.detail.isEmpty {
                                        Text(entry.detail)
                                            .font(.system(size: 11.5))
                                            .foregroundStyle(.secondary)
                                            .lineLimit(1)
                                    }
                                }
                                Spacer(minLength: 6)
                                if let glance, let temp = glance.temperature {
                                    HStack(spacing: 6) {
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
                            .padding(.horizontal, 12)
                            .padding(.vertical, 10)
                            .background(
                                RoundedRectangle(cornerRadius: 10, style: .continuous)
                                    .fill(isSelected ? IOSTheme.subtleFill(scheme) : Color.clear)
                            )
                            .contentShape(Rectangle())
                        }
                        .buttonStyle(.plain)
                    }
                }
                .padding(.horizontal, 10)
                .padding(.vertical, 10)
            }

            HairlineDivider()

            VStack(spacing: 8) {
                Button {
                    store.requestCurrentLocation()
                } label: {
                    HStack(spacing: 8) {
                        Image(systemName: "location")
                            .font(.system(size: 13))
                        Text("Use Current Location")
                            .font(.system(size: 13.5, weight: .medium))
                        Spacer()
                    }
                    .foregroundStyle(.primary)
                    .padding(.horizontal, 12)
                    .padding(.vertical, 8)
                }
                .buttonStyle(.plain)

                Button {
                    showSettingsSheet = true
                } label: {
                    HStack(spacing: 8) {
                        Circle()
                            .fill(sync.listener == .listening ? IOSTheme.color(for: .high, scheme: scheme) : Color.secondary.opacity(0.4))
                            .frame(width: 7, height: 7)
                        Text(sync.isEnabled ? "Tailscale Sync · \(sync.peers.count) peers" : "Settings & Sync")
                            .font(.system(size: 13, weight: .medium))
                            .foregroundStyle(.secondary)
                        Spacer()
                        Image(systemName: "slider.horizontal.3")
                            .font(.system(size: 13))
                            .foregroundStyle(.secondary)
                    }
                    .padding(.horizontal, 12)
                    .padding(.vertical, 8)
                }
                .buttonStyle(.plain)
            }
            .padding(.horizontal, 6)
            .padding(.vertical, 10)
        }
        .background(IOSTheme.elevated(scheme))
        .navigationSplitViewColumnWidth(min: 250, ideal: 280, max: 320)
    }

    private var iPadDetailHeader: some View {
        HStack(spacing: 16) {
            VStack(alignment: .leading, spacing: 2) {
                Text(store.city?.name ?? "Skysplit")
                    .font(.system(size: 20, weight: .semibold))
                if let subtitle = store.city?.subtitle, !subtitle.isEmpty {
                    Text(subtitle)
                        .font(.system(size: 12))
                        .foregroundStyle(.secondary)
                }
            }

            Spacer()

            IOSSegmentedBar(
                items: [PopoverTab.models, PopoverTab.radar, PopoverTab.accuracy],
                selection: $store.tab
            ) { tab in
                switch tab {
                case .models: return "Models"
                case .radar: return "Radar"
                case .accuracy: return "Accuracy"
                }
            }
            .frame(width: 280)

            Button {
                store.refresh(force: true)
            } label: {
                Image(systemName: "arrow.clockwise")
                    .font(.system(size: 15, weight: .medium))
                    .frame(width: 34, height: 34)
            }
            .buttonStyle(.plain)
            .accessibilityLabel("Refresh forecasts")

            Button {
                showShareSheet = true
            } label: {
                Image(systemName: "square.and.arrow.up")
                    .font(.system(size: 15, weight: .medium))
                    .frame(width: 34, height: 34)
            }
            .buttonStyle(.plain)
            .accessibilityLabel("Share forecast")
        }
        .padding(.horizontal, 28)
        .padding(.vertical, 12)
        .background(IOSTheme.background(scheme))
    }
}
