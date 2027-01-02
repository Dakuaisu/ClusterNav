import Foundation
import Network
import Testing
@testable import ClusterNav

/// The real connection to a relay, against a WebSocket server on this machine.
@MainActor
struct GroupTransportTests {
    let server: LocalServer
    let transport = WebSocketGroupTransport(goodbyeLimit: .seconds(1))
    let heard = Heard()

    init() throws {
        server = try LocalServer()
        transport.onOpen = { [heard] in heard.events.append("open") }
        transport.onText = { [heard] in heard.events.append($0) }
        transport.onAlive = { [heard] in heard.events.append("alive \($0)") }
        transport.onClose = { [heard] in heard.events.append("closed \($0.map(String.init) ?? "without a code")") }
    }

    @Test func leavingReleasesTheTransport() async throws {
        var client: WebSocketGroupTransport? = WebSocketGroupTransport()
        weak var released = client
        client?.connect(to: try await server.url())
        client?.close(after: nil)
        client = nil
        try await until { released == nil }
    }

    @Test func messagesGoBothWaysAndTheGoodbyeComesLast() async throws {
        server.onReady = { LocalServer.send("relay 2", on: $0) }
        transport.connect(to: try await server.url())
        try await until { heard.events.contains("relay 2") }
        transport.send("hello")
        transport.ping(3)
        try await until { heard.events.contains("alive 3") }
        transport.close(after: "goodbye")
        try await until { server.ending != nil }
        #expect(server.texts == ["hello", "goodbye"] && server.ending == .protocolCode(.normalClosure))
        #expect(heard.events == ["open", "relay 2", "alive 3"], "nothing is reported after it was closed here")
    }

    @Test func theRelaysReasonForClosingIsPassedOn() async throws {
        server.onReady = { LocalServer.close(UInt16(GroupRide.groupFull), on: $0) }
        transport.connect(to: try await server.url())
        try await until { heard.events.contains { $0.hasPrefix("closed") } }
        #expect(heard.events == ["open", "closed 4001"])
    }

    /// Reading stops for good after either, so the connection has to be given up.
    @Test(arguments: [true, false])
    func aConnectionThatCanNoLongerBeReadIsReported(isTooLong: Bool) async throws {
        server.onReady = { connection in
            if isTooLong { LocalServer.send(String(repeating: "x", count: WebSocketGroupTransport.tooLarge + 1), on: connection) } else { connection.forceCancel() }
        }
        transport.connect(to: try await server.url())
        try await until { heard.events.contains { $0.hasPrefix("closed") } }
        #expect(heard.events.last == "closed without a code" && heard.events.count { $0.hasPrefix("closed") } == 1)
    }

    /// Leaving the group without signal: the goodbye can't get out.
    @Test func aGoodbyeThatCantGetOutIsGivenUp() async throws {
        server.reads = false
        transport.connect(to: try await server.url())
        try await until { heard.events == ["open"] }
        for _ in 0..<2_000 { transport.send(String(repeating: "x", count: 8_000)) }
        transport.close(after: "goodbye")
        let session = try #require(transport.session)
        #expect(await session.allTasks.count == 1)
        for _ in 0..<100 where await !session.allTasks.isEmpty { try await Task.sleep(for: .milliseconds(50)) }
        #expect(await session.allTasks.isEmpty && !server.texts.contains("goodbye"))
    }

    private func until(_ condition: () -> Bool, sourceLocation: SourceLocation = #_sourceLocation) async throws {
        for _ in 0..<200 where !condition() { try await Task.sleep(for: .milliseconds(25)) }
        #expect(condition(), "\(heard.events) \(server.texts)", sourceLocation: sourceLocation)
    }
}

@MainActor
final class Heard { var events: [String] = [] }

@MainActor
final class LocalServer {
    private let listener: NWListener
    private var connections: [NWConnection] = []
    private(set) var texts: [String] = []
    private(set) var ending: NWProtocolWebSocket.CloseCode?
    var onReady: ((NWConnection) -> Void)?
    var reads = true

    init() throws {
        let options = NWProtocolWebSocket.Options(), parameters = NWParameters.tcp
        options.autoReplyPing = true
        parameters.defaultProtocolStack.applicationProtocols.insert(options, at: 0)
        parameters.requiredLocalEndpoint = .hostPort(host: .ipv4(.loopback), port: .any)
        listener = try NWListener(using: parameters)
        listener.newConnectionHandler = { [weak self] connection in MainActor.assumeIsolated { self?.accept(connection) } }
        listener.start(queue: .main)
    }

    deinit {
        listener.cancel()
        for connection in connections { connection.cancel() }
    }

    func url() async throws -> URL {
        for _ in 0..<200 where (listener.port?.rawValue ?? 0) == 0 { try await Task.sleep(for: .milliseconds(25)) }
        let port = try #require(listener.port)
        return try #require(URL(string: "ws://127.0.0.1:\(port.rawValue)/"))
    }

    private func accept(_ connection: NWConnection) {
        connections.append(connection)
        connection.stateUpdateHandler = { [weak self] state in
            guard case .ready = state else { return }
            MainActor.assumeIsolated {
                guard let self else { return }
                if self.reads { self.receive(on: connection) }
                self.onReady?(connection)
            }
        }
        connection.start(queue: .main)
    }

    private func receive(on connection: NWConnection) {
        connection.receiveMessage { [weak self] data, context, _, error in
            MainActor.assumeIsolated {
                guard let self, error == nil,
                      let frame = context?.protocolMetadata(definition: NWProtocolWebSocket.definition) as? NWProtocolWebSocket.Metadata else { return }
                if frame.opcode == .text, let data { self.texts.append(String(decoding: data, as: UTF8.self)) }
                if frame.opcode == .close { self.ending = frame.closeCode }
                self.receive(on: connection)
            }
        }
    }

    static func send(_ text: String, on connection: NWConnection) {
        send(Data(text.utf8), NWProtocolWebSocket.Metadata(opcode: .text), on: connection)
    }

    static func close(_ code: UInt16, on connection: NWConnection) {
        let frame = NWProtocolWebSocket.Metadata(opcode: .close)
        frame.closeCode = .privateCode(code)
        send(nil, frame, on: connection)
    }

    private static func send(_ data: Data?, _ frame: NWProtocolWebSocket.Metadata, on connection: NWConnection) {
        connection.send(content: data, contentContext: NWConnection.ContentContext(identifier: "frame", metadata: [frame]), isComplete: true, completion: .idempotent)
    }
}
