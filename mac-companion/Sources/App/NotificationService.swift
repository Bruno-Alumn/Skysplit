// SPDX-License-Identifier: LGPL-3.0-only
import Foundation
import UserNotifications

/// Native macOS `UNUserNotificationCenter` delivery for divergence and rain-starting alerts.
/// Safely no-ops when invoked outside a `.app` bundle (such as `--snapshot` or CLI tests).
@MainActor
final class NotificationService: NSObject, ObservableObject {
    @Published private(set) var permissionDenied = false

    /// Called when the user clicks a delivered notification to open the popover on the relevant city and tab.
    var onOpenTab: ((PopoverTab) -> Void)?
    var onOpenCityAndTab: ((Int?, PopoverTab) -> Void)?

    private let center: UNUserNotificationCenter?
    private let preferences: Preferences
    private var evaluationTask: Task<Void, Never>?

    init(preferences: Preferences = Preferences(), isLive: Bool = true) {
        self.preferences = preferences
        let isAppBundle = Bundle.main.bundleURL.pathExtension == "app" && Bundle.main.bundleIdentifier != nil
        self.center = (isLive && isAppBundle) ? UNUserNotificationCenter.current() : nil
        super.init()
        center?.delegate = self
    }

    deinit {
        evaluationTask?.cancel()
        center?.delegate = nil
    }

    func shutdown() {
        evaluationTask?.cancel()
        evaluationTask = nil
        onOpenTab = nil
        onOpenCityAndTab = nil
        center?.delegate = nil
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

    /// Evaluates current comparison against `settings` and delivers a native notification when authorized and rules match.
    func evaluateAndNotify(
        comparison: Comparison,
        city: City,
        settings: AlertSettings,
        formatter: UnitFormatter,
        uses24Hours: Bool? = nil,
        now: Date = Date(),
        radarStart: Date? = nil,
        radarPeakMmH: Double? = nil,
        officialWarnings: [WeatherAdvisory] = []
    ) {
        guard let center else { return }
        let cooldowns = preferences.alertCooldowns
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
            lastSentAt: preferences.lastAlertAt,
            cooldowns: cooldowns,
            uses24Hours: uses24Hours
        ) else { return }

        evaluationTask?.cancel()
        evaluationTask = Task { @MainActor [weak self] in
            guard let self, !Task.isCancelled else { return }
            let authStatus = await center.notificationSettings().authorizationStatus
            guard !Task.isCancelled else { return }
            let isAuthorized = authStatus == .authorized || authStatus == .provisional
            guard isAuthorized else {
                if authStatus == .denied {
                    self.permissionDenied = true
                }
                return
            }

            // Re-check enabled state & cooldown after async authorization lookup so concurrent evaluations
            // or minor backward NTP skew never double-deliver or fire after alerts were disabled.
            guard self.preferences.alertSettings.divergenceAlertsEnabled else { return }
            var latestCooldowns = self.preferences.alertCooldowns
            if let existing = latestCooldowns[notification.fingerprint],
               AlertEngine.isCooldownActive(sentAt: existing, now: now, cooldown: notification.cooldown) {
                return
            }

            let content = UNMutableNotificationContent()
            content.title = notification.title
            content.body = notification.body
            content.sound = .default
            content.userInfo = [
                "kind": notification.kind.rawValue,
                "cityID": city.id,
            ]

            let request = UNNotificationRequest(
                identifier: "skysplit.alert.\(city.id).\(notification.kind.rawValue)",
                content: content,
                trigger: nil
            )
            do {
                try await center.add(request)
                latestCooldowns[notification.fingerprint] = now
                self.preferences.alertCooldowns = latestCooldowns
                self.preferences.lastAlertFingerprint = notification.fingerprint
                self.preferences.lastAlertAt = now
            } catch {
                // Leave cooldown unconsumed if notification delivery fails.
            }
        }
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
        let userInfo = response.notification.request.content.userInfo
        let kindRaw = userInfo["kind"] as? String
        let cityID = userInfo["cityID"] as? Int
        let targetTab: PopoverTab = kindRaw == AlertNotification.Kind.rainStarting.rawValue ? .radar : .models
        await MainActor.run {
            if let onOpenCityAndTab = self.onOpenCityAndTab {
                onOpenCityAndTab(cityID, targetTab)
            } else {
                self.onOpenTab?(targetTab)
            }
        }
    }
}
