// SPDX-License-Identifier: LGPL-3.0-only
import Foundation
import Network

/// Lightweight read-only HTTP/1.1 TCP server on port `47836` for Home Assistant local / Tailscale integration.
/// Pure `Foundation` + `Network` (zero `AppKit`/`Cocoa` imports) so macOS and iOS/iPadOS share it directly.
///
/// Security invariants:
/// - Strictly rejects clients outside loopback, Tailscale (`100.64.0.0/10`, `fd7a:115c:a1e0::/48`), and private LAN.
/// - Caps request size to `HomeAssistantAPI.maxRequestBytes` (`8 KB`).
/// - GET-only (`405` for all other methods); never exposes API keys or sync passphrases.
/// - Bounded concurrency (`maxConnections = 16`) and short idle timeout (`10s`).
final class HomeAssistantServer: @unchecked Sendable {
    enum State: Equatable, Sendable {
        case ready(port: UInt16)
        case failed(String)
        case stopped
    }

    typealias SnapshotProvider = @Sendable () async -> HomeAssistantSnapshot

    private static let maxConnections = 16
    private static let connectionLifetime: TimeInterval = 10

    private let queue = DispatchQueue(label: "io.github.brunoalumn.skysplit.ha.server")
    private var listener: NWListener?
    private var connections: [ObjectIdentifier: NWConnection] = [:]
    private var generation = 0

    deinit {
        connections.values.forEach { $0.cancel() }
        listener?.cancel()
    }

    /// Starts listening for read-only Home Assistant HTTP/1.1 GET requests.
    /// - Parameters:
    ///   - port: defaults to `47836` (`0` picks an ephemeral port for tests).
    ///   - loopbackOnly: binds strictly to `127.0.0.1` (used by unit tests).
    func start(
        port: UInt16 = HomeAssistantAPI.defaultPort,
        loopbackOnly: Bool = false,
        onState: @escaping @Sendable (State) -> Void,
        provider: @escaping SnapshotProvider
    ) {
        queue.async {
            self.generation += 1
            let gen = self.generation
            self.close {
                guard self.generation == gen else { return }
                self.open(port: port, loopbackOnly: loopbackOnly, onState: onState, provider: provider)
            }
        }
    }

    func stop(onState: (@Sendable (State) -> Void)? = nil) {
        queue.async {
            self.generation += 1
            self.close { onState?(.stopped) }
        }
    }

    private func open(
        port: UInt16,
        loopbackOnly: Bool,
        onState: @escaping @Sendable (State) -> Void,
        provider: @escaping SnapshotProvider
    ) {
        let parameters = SyncTransport.tcpParameters()
        parameters.allowLocalEndpointReuse = true
        let wanted = NWEndpoint.Port(rawValue: port) ?? .any
        let listener: NWListener
        do {
            if loopbackOnly {
                parameters.requiredLocalEndpoint = .hostPort(host: .ipv4(.loopback), port: wanted)
                listener = try NWListener(using: parameters)
            } else {
                listener = try NWListener(using: parameters, on: wanted)
            }
        } catch {
            onState(.failed(error.localizedDescription))
            return
        }

        listener.stateUpdateHandler = { [weak self, weak listener] state in
            switch state {
            case .ready:
                onState(.ready(port: listener?.port?.rawValue ?? port))
            case let .failed(error):
                onState(.failed(error.localizedDescription))
                self?.queue.async {
                    guard let self, self.listener === listener else { return }
                    self.close {}
                }
            default:
                break
            }
        }
        listener.newConnectionHandler = { [weak self] connection in
            self?.accept(connection, provider: provider)
        }
        self.listener = listener
        listener.start(queue: queue)
    }

    private func close(then: @escaping () -> Void) {
        connections.values.forEach { $0.cancel() }
        connections = [:]
        guard let listener else {
            then()
            return
        }
        self.listener = nil
        var isDone = false
        let finish = {
            guard !isDone else { return }
            isDone = true
            then()
        }
        listener.newConnectionHandler = nil
        listener.stateUpdateHandler = { state in
            if case .cancelled = state { finish() }
        }
        listener.cancel()
        queue.asyncAfter(deadline: .now() + 2, execute: finish)
    }

    private func accept(_ connection: NWConnection, provider: @escaping SnapshotProvider) {
        guard connections.count < Self.maxConnections else {
            connection.cancel()
            return
        }
        let id = ObjectIdentifier(connection)
        connections[id] = connection
        connection.stateUpdateHandler = { [weak self] state in
            switch state {
            case .failed:
                connection.cancel()
            case .cancelled:
                self?.queue.async { self?.connections[id] = nil }
            default:
                break
            }
        }
        connection.start(queue: queue)
        queue.asyncAfter(deadline: .now() + Self.connectionLifetime) { [weak connection] in
            connection?.cancel()
        }
        receiveRequest(on: connection, buffer: Data(), provider: provider)
    }

    private func receiveRequest(
        on connection: NWConnection,
        buffer: Data,
        provider: @escaping SnapshotProvider
    ) {
        let remoteHost = SyncTransport.host(of: connection.currentPath?.remoteEndpoint ?? connection.endpoint)
        if let remoteHost, !HomeAssistantAPI.isAllowedClientIP(remoteHost) {
            sendAndClose(
                HomeAssistantAPI.errorResponse(status: 403, reason: "Forbidden", code: "forbidden"),
                on: connection
            )
            return
        }

        switch HomeAssistantAPI.parseRequest(buffer) {
        case .payloadTooLarge:
            sendAndClose(
                HomeAssistantAPI.errorResponse(status: 413, reason: "Payload Too Large", code: "payload_too_large"),
                on: connection
            )
            return
        case .badRequest:
            sendAndClose(
                HomeAssistantAPI.errorResponse(status: 400, reason: "Bad Request", code: "bad_request"),
                on: connection
            )
            return
        case let .request(parsed):
            guard HomeAssistantAPI.isAllowedClientIP(remoteHost) else {
                sendAndClose(
                    HomeAssistantAPI.errorResponse(status: 403, reason: "Forbidden", code: "forbidden"),
                    on: connection
                )
                return
            }
            Task {
                let snapshot = await provider()
                let response = HomeAssistantAPI.route(parsed, remoteHost: remoteHost, snapshot: snapshot)
                self.queue.async {
                    self.sendAndClose(response, on: connection)
                }
            }
            return
        case .incomplete:
            break
        }

        let remainingBudget = HomeAssistantAPI.maxRequestBytes - buffer.count + 1
        guard remainingBudget > 0 else {
            sendAndClose(
                HomeAssistantAPI.errorResponse(status: 413, reason: "Payload Too Large", code: "payload_too_large"),
                on: connection
            )
            return
        }

        connection.receive(minimumIncompleteLength: 1, maximumLength: min(4096, remainingBudget)) { [weak self] data, _, isComplete, error in
            guard let self else {
                connection.cancel()
                return
            }
            var updated = buffer
            if let data {
                updated.append(data)
            }
            if updated.count > HomeAssistantAPI.maxRequestBytes {
                self.sendAndClose(
                    HomeAssistantAPI.errorResponse(status: 413, reason: "Payload Too Large", code: "payload_too_large"),
                    on: connection
                )
                return
            }
            if isComplete || error != nil {
                if case let .request(parsed) = HomeAssistantAPI.parseRequest(updated) {
                    let host = SyncTransport.host(of: connection.currentPath?.remoteEndpoint ?? connection.endpoint)
                    Task {
                        let snapshot = await provider()
                        let response = HomeAssistantAPI.route(parsed, remoteHost: host, snapshot: snapshot)
                        self.queue.async {
                            self.sendAndClose(response, on: connection)
                        }
                    }
                } else {
                    connection.cancel()
                }
                return
            }
            self.receiveRequest(on: connection, buffer: updated, provider: provider)
        }
    }

    private func sendAndClose(_ response: HomeAssistantAPI.HTTPResponse, on connection: NWConnection) {
        let payload = response.serialized()
        connection.send(content: payload, isComplete: true, completion: .contentProcessed { _ in
            connection.cancel()
        })
    }
}
