import Foundation
import Network
import WozaiCore

@main
struct Interop {
    static func main() async throws {
        let arguments = CommandLine.arguments
        let initiator = arguments[1] == "client"
        let files = arguments.contains("--files")
        let reads = arguments.contains("--reads")
        let stream: NWByteStream
        let listener: NWListener?
        if initiator {
            stream = try NWByteStream(host: "127.0.0.1", port: UInt16(arguments[2])!)
            listener = nil
        } else {
            let tcp = NWProtocolTCP.Options(); tcp.noDelay = true
            let parameters = NWParameters(tls: nil, tcp: tcp)
            parameters.requiredLocalEndpoint = .hostPort(host: "127.0.0.1", port: .any)
            let server = try NWListener(using: parameters)
            listener = server
            stream = try await withCheckedThrowingContinuation { continuation in
                let gate = AcceptGate(continuation)
                server.newConnectionHandler = { gate.finish(.success(NWByteStream(connection: $0))) }
                server.stateUpdateHandler = { state in
                    do {
                        if case .ready = state, let port = server.port {
                            try String(port.rawValue).write(toFile: arguments[2], atomically: true, encoding: .utf8)
                        } else if case .failed(let error) = state { gate.finish(.failure(error)) }
                    } catch { gate.finish(.failure(error)) }
                }
                let queue = DispatchQueue(label: "interop-listener")
                server.start(queue: queue)
                queue.asyncAfter(deadline: .now() + 25) { gate.finish(.failure(WozaiError.timeout)) }
            }
        }
        defer { listener?.cancel(); stream.close() }
        try await stream.start()
        // Only the ATT delivery is substituted. The production BLE byte adapter and NIM4 run unchanged.
        let carrier: any ByteStream
        var values: Task<Void, Never>?
        if arguments.contains("--ble-values") {
            let ble = BLEByteStream(valueSize: 185, send: { value in
                try await stream.write(Data([UInt8(value.count >> 8), UInt8(value.count & 255)]) + value)
            }, closed: {})
            carrier = ble
            values = Task {
                do {
                    while !Task.isCancelled {
                        let prefix = try await stream.readExactly(2)
                        let count = Int(prefix[0]) * 256 + Int(prefix[1])
                        guard (1...512).contains(count), ble.receive(try await stream.readExactly(count)) else { throw WozaiError.protocolViolation }
                    }
                } catch { ble.receive(Data([1])) }
            }
        } else { carrier = stream }
        defer { values?.cancel(); carrier.close() }
        let directory = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: directory) }
        let store = try ChatStore(url: directory.appendingPathComponent("chat.sqlite"))
        let identity = DeviceIdentity()
        let source = directory.appendingPathComponent("swift-source.bin")
        if files { try Data((0..<(3 * 1024 * 1024 + 17)).map { UInt8(truncatingIfNeeded: $0 * 31 + 7) }).write(to: source) }
        let harness = Harness(store: store, identity: identity, fileSource: files ? source : nil, reads: reads)
        let session = ChatSession(stream: carrier, identity: identity, nickname: "Apple interop peer", initiator: initiator, store: store, attachmentDirectory: files ? directory.appendingPathComponent("received") : nil) { event in
            await harness.handle(event)
        }
        await harness.attach(session)
        let timeout = Task {
            do { try await Task.sleep(for: .seconds(25)); await session.stop(reason: "Interop deadline exceeded") } catch {}
        }
        let observing = Task {
            guard reads else { return }
            while !Task.isCancelled {
                await harness.observeText()
                do { try await Task.sleep(for: .milliseconds(100)) } catch { return }
            }
        }
        await session.run()
        observing.cancel()
        timeout.cancel()
        try await harness.verify()
        print(files ? "PASS: Swift streaming file interoperability in a real Noise session" : "PASS: Swift ChatSession durable text/ACK, production Java interop, Unicode whitespace nickname/text, safety code")
    }
}

private actor Harness {
    let store: ChatStore
    let identity: DeviceIdentity
    let fileSource: URL?
    let reads: Bool
    var session: ChatSession?
    var peer: VerifiedPeer?
    var longSent = false
    var closedNormally = false
    var failure: String?
    init(store: ChatStore, identity: DeviceIdentity, fileSource: URL?, reads: Bool) { self.store = store; self.identity = identity; self.fileSource = fileSource; self.reads = reads }
    func attach(_ session: ChatSession) { self.session = session }
    func handle(_ event: SessionEvent) async {
        do {
            switch event {
            case .consent: try await session?.approve(remember: false)
            case .ready(let peer):
                self.peer = peer
                let code = try SafetyCode.make(identity.root, peer.root)
                try await session?.sendText((fileSource == nil ? "Hello from Apple\n" : "Swift 你好 👩‍💻\n") + code)
                if let fileSource { _ = try await session?.sendFile(fileSource) }
            case .attachmentOffer(let info):
                if let info { try await session?.acceptFile(info.id, accept: fileSource != nil) }
            case .textLimit(_, let limit):
                if fileSource == nil && limit == TextLimits.extended && !longSent {
                    longSent = true
                    try await session?.sendText(String(repeating: "中", count: 10922) + "ab")
                }
            case .changed, .transfer, .incomingText: break
            case .closed(let reason): closedNormally = reason == nil; failure = reason
            }
        } catch { failure = error.localizedDescription; await session?.stop(reason: failure) }
    }
    // Explicit synthetic display evidence; native visibility is verified separately.
    func observeText() async {
        guard reads, let peer, let session else { return }
        do { let ids = try await store.messages(peerID: peer.id).filter { !$0.outgoing }.map(\.id); _ = try await session.observedMessages(peerID: peer.id, ids: ids) }
        catch { failure = error.localizedDescription }
    }
    func verify() async throws {
        guard closedNormally, failure == nil, let peer else { throw NSError(domain: "Interop", code: 1, userInfo: [NSLocalizedDescriptionKey: failure ?? "Peer did not close normally"]) }
        let messages = try await store.messages(peerID: peer.id)
        let code = try SafetyCode.make(identity.root, peer.root)
        if let fileSource {
            let records = try await session?.transfers() ?? []
            guard messages.count == 3, records.contains(where: { $0.outgoing && $0.state == "saved" }),
                  let incoming = records.first(where: { !$0.outgoing && $0.state == "received" }),
                  try Data(contentsOf: incoming.destination) == Data(contentsOf: fileSource),
                  messages.contains(where: { $0.outgoing && $0.status == .delivered }) else { throw WozaiError.protocolViolation }
            print("PASS: Swift production NIM4 file send/receive, block/whole hashes, durable saved receipts")
            return
        }
        let expectedStatus: MessageStatus = reads ? .read : .delivered
        guard messages.count == 5, longSent,
              messages.filter({ $0.body == String(repeating: "中", count: 10922) + "ab" }).count == 2,
              messages.filter({ $0.outgoing && $0.status == expectedStatus }).count == 2, peer.nickname == "\u{00a0}",
              messages.contains(where: { !$0.outgoing && $0.body == "Hello from Java\n" + code }),
              messages.contains(where: { !$0.outgoing && $0.body == "\u{00a0}\u{2003}" }),
              messages.contains(where: { $0.outgoing && $0.status == expectedStatus && $0.body == "Hello from Apple\n" + code }) else { throw WozaiError.protocolViolation }
        if reads {
            let pending = try await store.pendingReads(peerID: peer.id)
            guard pending.isEmpty else { throw WozaiError.protocolViolation }
            print("PASS: Swift durable read states and acknowledged outbox, uppercase Java ID normalization")
        }
    }
}

private final class AcceptGate: @unchecked Sendable {
    let lock = NSLock()
    var continuation: CheckedContinuation<NWByteStream, Error>?
    init(_ continuation: CheckedContinuation<NWByteStream, Error>) { self.continuation = continuation }
    func finish(_ result: Result<NWByteStream, Error>) {
        lock.lock(); let pending = continuation; continuation = nil; lock.unlock()
        if let pending { pending.resume(with: result) }
        else if case .success(let stream) = result { stream.close() }
    }
}
