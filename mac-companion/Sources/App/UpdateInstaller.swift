// SPDX-License-Identifier: LGPL-3.0-only
import AppKit
import Foundation
import Security

/// Downloads a release, checks who signed it, and puts it in place of the app.
enum UpdateInstaller {
    private static let maxArchiveBytes: Int64 = 64 * 1024 * 1024

    /// Nothing is changed unless every check passes, and the app that was there stays if it can't be replaced.
    ///
    /// - Returns: where the new app is.
    static func install(_ release: AppRelease, current: String, session: URLSession) async throws -> URL {
        guard NetworkSecurity.isAllowedURL(release.downloadURL, policy: .githubUpdates) else {
            throw UpdateFailure.download
        }
        let files = FileManager.default
        let destination = UpdateRules.destination(for: Bundle.main.bundleURL) { files.isWritableFile(atPath: $0.path) }
        guard files.isWritableFile(atPath: destination.deletingLastPathComponent().path) else {
            throw UpdateFailure.notWritable
        }

        // On the same volume as the app, so that replacing it is a mere change of names.
        guard let work = try? files.url(
            for: .itemReplacementDirectory, in: .userDomainMask, appropriateFor: destination, create: true
        ) else { throw UpdateFailure.notWritable }
        defer { try? files.removeItem(at: work) }

        let archive = work.appendingPathComponent("update.zip")
        do {
            let (file, response) = try await session.download(from: release.downloadURL)
            if let http = response as? HTTPURLResponse {
                if !(200..<300).contains(http.statusCode) {
                    try? files.removeItem(at: file)
                    throw URLError(.badServerResponse)
                }
                if http.expectedContentLength > maxArchiveBytes {
                    try? files.removeItem(at: file)
                    throw URLError(.dataLengthExceedsMaximum)
                }
            }
            let size = (try? file.resourceValues(forKeys: [.fileSizeKey]).fileSize).map(Int64.init) ?? 0
            if size <= 0 || size > maxArchiveBytes {
                try? files.removeItem(at: file)
                throw URLError(.dataLengthExceedsMaximum)
            }
            try files.moveItem(at: file, to: archive)
        } catch {
            throw UpdateFailure.download
        }

        let folder = work.appendingPathComponent("app", isDirectory: true)
        guard await run("/usr/bin/ditto", ["-x", "-k", archive.path, folder.path]) else { throw UpdateFailure.invalidApp }
        let app = folder.appendingPathComponent("SkysplitBar.app", isDirectory: true)
        try verify(app, release: release, current: current)

        if files.fileExists(atPath: destination.path) {
            // Never something else that has the same name.
            guard info(of: destination)["CFBundleIdentifier"] as? String == UpdateRules.bundleID else {
                throw UpdateFailure.notWritable
            }
            do {
                _ = try files.replaceItemAt(destination, withItemAt: app, options: .usingNewMetadataOnly)
            } catch {
                throw UpdateFailure.notWritable
            }
        } else {
            do { try files.moveItem(at: app, to: destination) } catch { throw UpdateFailure.notWritable }
        }
        return destination
    }

    private static func verify(_ app: URL, release: AppRelease, current: String) throws {
        var code: SecStaticCode?
        var requirement: SecRequirement?
        let flags = SecCSFlags(rawValue: kSecCSCheckAllArchitectures | kSecCSStrictValidate | kSecCSCheckNestedCode)
        guard
            SecStaticCodeCreateWithPath(app as CFURL, [], &code) == errSecSuccess, let code,
            SecRequirementCreateWithString(UpdateRules.signingRequirement as CFString, [], &requirement) == errSecSuccess,
            let requirement,
            SecStaticCodeCheckValidity(code, flags, requirement) == errSecSuccess
        else { throw UpdateFailure.invalidApp }

        let system = ProcessInfo.processInfo.operatingSystemVersion
        if let problem = UpdateRules.problem(with: info(of: app), release: release, current: current, system: system) {
            throw problem
        }
    }

    /// Read from the file: `Bundle` remembers what was at the same place before.
    private static func info(of app: URL) -> [String: Any] {
        guard
            let data = try? Data(contentsOf: app.appendingPathComponent("Contents/Info.plist")),
            let plist = try? PropertyListSerialization.propertyList(from: data, format: nil)
        else { return [:] }
        return plist as? [String: Any] ?? [:]
    }

    private static func run(_ tool: String, _ arguments: [String]) async -> Bool {
        await withCheckedContinuation { continuation in
            let process = Process()
            process.executableURL = URL(fileURLWithPath: tool)
            process.arguments = arguments
            process.terminationHandler = { continuation.resume(returning: $0.terminationStatus == 0) }
            do {
                try process.run()
            } catch {
                process.terminationHandler = nil
                continuation.resume(returning: false)
            }
        }
    }

    /// Quits, and opens the new app once this one is gone.
    @MainActor
    static func relaunch(_ app: URL) {
        let process = Process()
        process.executableURL = URL(fileURLWithPath: "/bin/sh")
        // The path is an argument, never a part of the script.
        process.arguments = [
            "-c", #"while kill -0 "$1" 2>/dev/null; do sleep 0.1; done; exec /usr/bin/open "$2""#, "sh",
            String(ProcessInfo.processInfo.processIdentifier), app.path,
        ]
        // Without it, better to keep running until the user quits than to disappear.
        guard (try? process.run()) != nil else { return }
        NSApp.terminate(nil)
    }
}
