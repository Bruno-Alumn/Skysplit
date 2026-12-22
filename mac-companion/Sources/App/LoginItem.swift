// SPDX-License-Identifier: LGPL-3.0-only
import Foundation
import ServiceManagement

/// Whether the app opens when the user logs in. macOS keeps the setting: it is the one shown in
/// System Settings › General › Login Items.
@MainActor
final class LoginItem: ObservableObject {
    @Published private(set) var isEnabled = false
    /// Why the last change didn't work.
    @Published private(set) var failure: String?

    /// - Parameter isAvailable: false leaves the settings of the Mac alone, for snapshots.
    init(isAvailable: Bool = true) {
        self.isAvailable = isAvailable
        refresh()
    }

    private let isAvailable: Bool

    /// The setting can be changed in System Settings while the app is running.
    func refresh() {
        guard isAvailable else { return }
        let status = SMAppService.mainApp.status
        if isEnabled != (status == .enabled) { isEnabled = status == .enabled }
    }

    func toggle() {
        set(!isEnabled)
    }

    func set(_ isOn: Bool) {
        guard isAvailable else { return }
        failure = nil
        do {
            if isOn {
                try SMAppService.mainApp.register()
            } else {
                try SMAppService.mainApp.unregister()
            }
        } catch {
            failure = isOn
                ? "Couldn't add Skysplit to the login items: \(error.localizedDescription)"
                : "Couldn't remove Skysplit from the login items: \(error.localizedDescription)"
        }
        refresh()
        if isOn, !isEnabled, failure == nil, SMAppService.mainApp.status == .requiresApproval {
            failure = "Allow Skysplit in System Settings › General › Login Items."
            SMAppService.openSystemSettingsLoginItems()
        }
    }
}
