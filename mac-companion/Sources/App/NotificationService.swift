// SPDX-License-Identifier: LGPL-3.0-only
import Foundation
import UserNotifications

/// Native macOS `UNUserNotificationCenter` delivery for divergence and rain-starting alerts.
/// Safely no-ops when invoked outside a `.app` bundle (such as `--snapshot` or CLI tests).
@MainActor
final class NotificationService: NSObject, ObservableObject {
    @Published private(set) var permissionDenied = false

    /// Called when the user clicks a delivered notification to open the popover on the relevant tab.
    var onOpenTab: ((PopoverTab) -> Void)?

    private let center: UNUserNotificationCenter?
    private let preferences: Preferences

    init(preferences: Preferences = Preferences(), isLive: Bool = true) {
        self.preferences = preferences
        let isAppBundle = Bundle.main.bundleURL.pathExtension == "app" && Bundle.main.bundleIdentifier != nil
        self.center = (isLive && isAppBundle) ? UNUserNotificationCenter.current() : nil
        super.init()
        center?.delegate = self
    }

    /// Requests macOS notification authorization when alerts are enabled.
    /// Returns true if permission is granted (or running in a non-bundled test environment).
    func requestAuthorization() async -> Bool {
        guard let center else {
            permissionDenied = false
            return true
        }
        do {
            let granted = try await center.requestAuthorization(options: [.alert, .sound])
            permissionDenied = !granted
            return granted
        } catch {
            permissionDenied = true
            return false
        }
    }

    func dismissPermissionNotice() {
        permissionDenied = false
    }

    /// Evaluates current comparison against `settings` and delivers a native notification when rules match.
    func evaluateAndNotify(
        comparison: Comparison,
        city: City,
        settings: AlertSettings,
        formatter: UnitFormatter,
        now: Date = Date(),
        radarStart: Date? = nil,
        radarPeakMmH: Double? = nil,
        officialWarnings: [WeatherAdvisory] = []
    ) {
        guard let center else { return }
        guard let notification = AlertEngine.evaluate(
            comparison: comparison,
            city: city,
            settings: settings,
            formatter: formatter,
            now: now,
            radarStart: radarStart,
            radarPeakMmH: radarPeakMmH,
            officialWarnings: officialWarnings,
            lastFingerprint: preferences.lastAlertFingerprint,
            lastSentAt: preferences.lastAlertAt
        ) else { return }

        preferences.lastAlertFingerprint = notification.fingerprint
        preferences.lastAlertAt = now

        let content = UNMutableNotificationContent()
        content.title = notification.title
        content.body = notification.body
        content.sound = .default
        content.userInfo = ["kind": notification.kind.rawValue]

        let request = UNNotificationRequest(
            identifier: "skysplit.alert.\(notification.kind.rawValue)",
            content: content,
            trigger: nil
        )
        center.add(request, withCompletionHandler: nil)
    }
}

extension NotificationService: UNUserNotificationCenterDelegate {
    nonisolated func userNotificationCenter(
        _ center: UNUserNotificationCenter,
        willPresent notification: UNNotification
    ) async -> UNNotificationPresentationOptions {
        [.banner, .sound]
    }

    nonisolated func userNotificationCenter(
        _ center: UNUserNotificationCenter,
        didReceive response: UNNotificationResponse
    ) async {
        let kindRaw = response.notification.request.content.userInfo["kind"] as? String
        let targetTab: PopoverTab = kindRaw == AlertNotification.Kind.rainStarting.rawValue ? .radar : .models
        await MainActor.run {
            self.onOpenTab?(targetTab)
        }
    }
}
