// SPDX-License-Identifier: LGPL-3.0-only
import SwiftUI

/// Adaptive root view:
/// - iPhone & narrow Split View / Slide Over / Stage Manager (`< 760 pt` or compact): minimalist top city header + bottom thumb-reachable tab bar (`Models`, `Radar`, `Accuracy`) + native sheets.
/// - Wide iPadOS (`regular` horizontal size class AND actual width `>= 760 pt`): 2-pane `NavigationSplitView` with saved cities & glances sidebar + responsive detail workspace.
struct RootView: View {
    @ObservedObject var store: IOSWeatherStore
    @ObservedObject var sync: IOSTailscaleSyncService
    var initialShowSettings: Bool = false
    var initialShowCities: Bool = false

    @Environment(\.horizontalSizeClass) private var sizeClass
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize
    @Environment(\.colorScheme) private var scheme
    @Environment(\.colorSchemeContrast) private var contrast
    @ScaledMetric(relativeTo: .body) private var scaledToolbarIcon: CGFloat = 17
    @ScaledMetric(relativeTo: .body) private var scaledTabIcon: CGFloat = 18

    private var toolbarIconSize: CGFloat { min(scaledToolbarIcon, 24) }
    private var tabIconSize: CGFloat { min(scaledTabIcon, 26) }

    @State private var showCitiesSheet = false
    @State private var showSettingsSheet = false
    @State private var showShareSheet = false
    @State private var hasAppliedInitialSheet = false
    @State private var splitVisibility: NavigationSplitViewVisibility = .all
    @State private var detailWidth: CGFloat = 0

    var body: some View {
        GeometryReader { geo in
            let useSplitLayout = sizeClass == .regular && geo.size.width >= 760
            Group {
                if useSplitLayout {
                    iPadLayout
                } else {
                    iPhoneLayout(availableWidth: geo.size.width)
                }
            }
            .frame(maxWidth: .infinity, maxHeight: .infinity)
        }
        .onAppear {
            if !hasAppliedInitialSheet {
                hasAppliedInitialSheet = true
                if initialShowSettings {
                    showSettingsSheet = true
                } else if initialShowCities {
                    showCitiesSheet = true
                }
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

    // MARK: - iPhone / Compact / Narrow Split View Layout

    private func iPhoneLayout(availableWidth: CGFloat) -> some View {
        let isWideSinglePane = availableWidth >= 680 && !dynamicTypeSize.isAccessibilitySize
        return VStack(spacing: 0) {
            compactTopBar
            HairlineDivider()

            Group {
                switch store.tab {
                case .models:
                    ModelsView(store: store, isRegularWidth: isWideSinglePane)
                case .radar:
                    RadarView(store: store, radar: store.radar, isRegularWidth: isWideSinglePane)
                case .accuracy:
                    AccuracyView(store: store, isRegularWidth: isWideSinglePane)
                }
            }
            .frame(maxWidth: .infinity, maxHeight: .infinity)

            HairlineDivider()
            compactBottomTabBar
        }
        .background(IOSTheme.background(scheme).ignoresSafeArea())
    }

    private var compactTopBar: some View {
        HStack(spacing: 8) {
            Button {
                showCitiesSheet = true
            } label: {
                HStack(spacing: 6) {
                    if store.followsLocation {
                        Image(systemName: "location.fill")
                            .font(.caption)
                            .foregroundStyle(IOSTheme.accent(scheme))
                            .accessibilityHidden(true)
                    }
                    Text(store.city?.name ?? "Choose City")
                        .font(.headline)
                        .foregroundStyle(.primary)
                        .lineLimit(1)
                        .minimumScaleFactor(0.8)
                    Image(systemName: "chevron.down")
                        .font(.caption2.weight(.semibold))
                        .foregroundStyle(.secondary)
                        .accessibilityHidden(true)
                }
                .frame(minHeight: 40)
                .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .accessibilityLabel("Active city \(store.city?.name ?? "none")")
            .accessibilityHint("Double-tap to switch or search cities.")
            .accessibilityAddTraits(.isHeader)

            Spacer(minLength: 4)

            if store.isOffline {
                Text("Offline")
                    .font(.caption2.weight(.semibold))
                    .foregroundStyle(IOSTheme.warning(scheme))
                    .accessibilityLabel("Offline mode")
            }

            Button {
                showShareSheet = true
            } label: {
                Image(systemName: "square.and.arrow.up")
                    .font(.system(size: toolbarIconSize, weight: .medium))
                    .foregroundStyle(.primary)
                    .frame(width: 42, height: 42)
                    .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .accessibilityLabel("Share forecast")

            Button {
                showSettingsSheet = true
            } label: {
                ZStack(alignment: .topTrailing) {
                    Image(systemName: "slider.horizontal.3")
                        .font(.system(size: toolbarIconSize, weight: .medium))
                        .foregroundStyle(.primary)
                        .frame(width: 42, height: 42)
                    if sync.isLocalNetworkDenied {
                        Circle()
                            .fill(IOSTheme.warning(scheme))
                            .frame(width: 8, height: 8)
                            .offset(x: -6, y: 7)
                            .accessibilityHidden(true)
                    }
                }
                .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .accessibilityLabel(sync.isLocalNetworkDenied ? "Settings and Tailscale Sync, Local Network access needed" : "Settings and Tailscale Sync")
        }
        .padding(.horizontal, IOSTheme.horizontalPadding)
        .padding(.vertical, 6)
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
                    .font(.system(size: tabIconSize, weight: isSelected ? .semibold : .regular))
                    .accessibilityHidden(true)
                Text(title)
                    .font(.caption2.weight(isSelected ? .semibold : .medium))
                    .lineLimit(1)
                    .minimumScaleFactor(0.65)
            }
            .padding(.horizontal, 6)
            .foregroundStyle(isSelected ? IOSTheme.accent(scheme) : .secondary)
            .frame(maxWidth: .infinity, minHeight: 44)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityLabel("\(title) tab")
        .accessibilityAddTraits(isSelected ? .isSelected : [])
    }

    // MARK: - iPadOS Adaptive Layout (Regular 2-Pane Split)

    private var iPadLayout: some View {
        let effectiveDetailWidth = detailWidth > 0 ? detailWidth : 640
        let detailIsWide = effectiveDetailWidth >= 700 && !dynamicTypeSize.isAccessibilitySize

        return NavigationSplitView(columnVisibility: $splitVisibility) {
            iPadSidebar
        } detail: {
            VStack(spacing: 0) {
                iPadDetailHeader(availableWidth: effectiveDetailWidth)
                HairlineDivider()
                Group {
                    switch store.tab {
                    case .models:
                        ModelsView(store: store, isRegularWidth: detailIsWide)
                    case .radar:
                        RadarView(store: store, radar: store.radar, isRegularWidth: detailIsWide)
                    case .accuracy:
                        AccuracyView(store: store, isRegularWidth: detailIsWide)
                    }
                }
                .frame(maxWidth: .infinity, maxHeight: .infinity)
            }
            .measureWidth($detailWidth)
            .background(IOSTheme.background(scheme))
        }
        .navigationSplitViewStyle(.balanced)
    }

    private var iPadSidebar: some View {
        VStack(spacing: 0) {
            HStack {
                Text("Skysplit")
                    .font(.title3.weight(.semibold))
                    .accessibilityAddTraits(.isHeader)
                Spacer()
                Button {
                    showCitiesSheet = true
                } label: {
                    Image(systemName: "plus")
                        .font(.subheadline.weight(.semibold))
                        .frame(width: 34, height: 34)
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
                            sidebarCityLabel(
                                city: saved,
                                detail: entry.detail,
                                glance: glance,
                                isSelected: isSelected
                            )
                            .padding(.horizontal, 12)
                            .padding(.vertical, 10)
                            .background(
                                RoundedRectangle(cornerRadius: 10, style: .continuous)
                                    .fill(isSelected ? IOSTheme.subtleFill(scheme) : Color.clear)
                            )
                            .contentShape(Rectangle())
                        }
                        .buttonStyle(.plain)
                        .accessibilityElement(children: .ignore)
                        .accessibilityLabel(sidebarCityAccessibilityLabel(city: saved, detail: entry.detail, glance: glance))
                        .accessibilityAddTraits(isSelected ? .isSelected : [])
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
                            .font(.footnote)
                            .accessibilityHidden(true)
                        Text("Use Current Location")
                            .font(.subheadline.weight(.medium))
                            .lineLimit(2)
                        Spacer()
                    }
                    .foregroundStyle(.primary)
                    .padding(.horizontal, 12)
                    .padding(.vertical, 8)
                    .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .accessibilityLabel("Use current location")

                Button {
                    showSettingsSheet = true
                } label: {
                    HStack(spacing: 8) {
                        Circle()
                            .fill(sidebarSyncDotColor)
                            .frame(width: 7, height: 7)
                            .accessibilityHidden(true)
                        Text(sidebarSyncText)
                            .font(.footnote.weight(.medium))
                            .foregroundStyle(sync.isLocalNetworkDenied ? IOSTheme.warning(scheme) : .secondary)
                            .lineLimit(2)
                        Spacer()
                        Image(systemName: "slider.horizontal.3")
                            .font(.footnote)
                            .foregroundStyle(.secondary)
                            .accessibilityHidden(true)
                    }
                    .padding(.horizontal, 12)
                    .padding(.vertical, 8)
                    .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .accessibilityLabel(sync.isLocalNetworkDenied ? "Settings and Sync, Local Network access needed" : "Settings and Tailscale Sync, \(sync.peers.count) peers")
            }
            .padding(.horizontal, 6)
            .padding(.vertical, 10)
        }
        .background(IOSTheme.elevated(scheme))
        .navigationSplitViewColumnWidth(min: 240, ideal: 276, max: 320)
    }

    @ViewBuilder
    private func sidebarCityLabel(city: City, detail: String, glance: CityGlance?, isSelected: Bool) -> some View {
        if dynamicTypeSize.isAccessibilitySize {
            VStack(alignment: .leading, spacing: 4) {
                Text(city.name)
                    .font(.body.weight(isSelected ? .semibold : .medium))
                    .foregroundStyle(.primary)
                    .fixedSize(horizontal: false, vertical: true)
                if !detail.isEmpty {
                    Text(detail)
                        .font(.caption)
                        .foregroundStyle(.secondary)
                }
                if let glance, let temp = glance.temperature {
                    HStack(spacing: 6) {
                        if let conf = glance.confidence {
                            Circle()
                                .fill(IOSTheme.color(for: conf, scheme: scheme))
                                .frame(width: 8, height: 8)
                        }
                        Text(store.formatter.temperature(temp.median))
                            .font(.headline.weight(.medium))
                            .monospacedDigit()
                            .foregroundStyle(.primary)
                    }
                }
            }
            .frame(maxWidth: .infinity, alignment: .leading)
        } else {
            HStack(spacing: 10) {
                VStack(alignment: .leading, spacing: 2) {
                    Text(city.name)
                        .font(.subheadline.weight(isSelected ? .semibold : .medium))
                        .foregroundStyle(.primary)
                        .lineLimit(1)
                    if !detail.isEmpty {
                        Text(detail)
                            .font(.caption)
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
                            .font(.headline.weight(.medium))
                            .monospacedDigit()
                            .foregroundStyle(.primary)
                    }
                }
            }
        }
    }

    private func sidebarCityAccessibilityLabel(city: City, detail: String, glance: CityGlance?) -> String {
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

    private var sidebarSyncDotColor: Color {
        if sync.isLocalNetworkDenied { return IOSTheme.warning(scheme) }
        return sync.listener == .listening ? IOSTheme.color(for: .high, scheme: scheme) : Color.secondary.opacity(0.4)
    }

    private var sidebarSyncText: String {
        if sync.isLocalNetworkDenied { return "Local Network needed" }
        return sync.isEnabled ? "Tailscale Sync · \(sync.peers.count) peers" : "Settings & Sync"
    }

    private func iPadDetailHeader(availableWidth: CGFloat) -> some View {
        let useCompactHeader = availableWidth < 600 || dynamicTypeSize.isAccessibilitySize
        let hPad: CGFloat = availableWidth >= 700 ? 28 : IOSTheme.horizontalPadding

        return Group {
            if useCompactHeader {
                VStack(alignment: .leading, spacing: 10) {
                    HStack(spacing: 10) {
                        detailCityTitle
                        Spacer(minLength: 8)
                        detailHeaderActions
                    }
                    detailTabSwitcher
                }
            } else {
                HStack(spacing: 14) {
                    detailCityTitle
                    Spacer(minLength: 8)
                    detailTabSwitcher
                        .frame(minWidth: 210, maxWidth: 280)
                    detailHeaderActions
                }
            }
        }
        .padding(.horizontal, hPad)
        .padding(.vertical, 12)
        .background(IOSTheme.background(scheme))
    }

    private var detailCityTitle: some View {
        VStack(alignment: .leading, spacing: 2) {
            Text(store.city?.name ?? "Skysplit")
                .font(.title3.weight(.semibold))
                .lineLimit(1)
                .minimumScaleFactor(0.85)
                .accessibilityAddTraits(.isHeader)
            if let subtitle = store.city?.subtitle, !subtitle.isEmpty {
                Text(subtitle)
                    .font(.caption)
                    .foregroundStyle(.secondary)
                    .lineLimit(1)
            }
        }
    }

    private var detailTabSwitcher: some View {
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
    }

    private var detailHeaderActions: some View {
        HStack(spacing: 4) {
            Button {
                store.refresh(force: true)
            } label: {
                Image(systemName: "arrow.clockwise")
                    .font(.system(size: toolbarIconSize, weight: .medium))
                    .frame(width: 42, height: 42)
                    .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .accessibilityLabel("Refresh forecasts")

            Button {
                showShareSheet = true
            } label: {
                Image(systemName: "square.and.arrow.up")
                    .font(.system(size: toolbarIconSize, weight: .medium))
                    .frame(width: 42, height: 42)
                    .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .accessibilityLabel("Share forecast")
        }
    }
}
