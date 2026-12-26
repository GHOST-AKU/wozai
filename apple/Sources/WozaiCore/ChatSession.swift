import Foundation

public enum SessionEvent: Sendable {
    case consent(VerifiedPeer)
    case ready(VerifiedPeer)
    case mutations(String)
    case textLimit(String, Int)
    case changed(String)
    case incomingText(VerifiedPeer, NIMFrame)
    case attachmentOffer(AttachmentInfo?)
    case transfer(AttachmentRecord)
    case closed(String?)
}

/// Session deadlines use elapsed time; wall-clock corrections only affect displayed timestamps.
struct SessionDeadlines: Sendable {
    enum Action: Equatable, Sendable { case none, ping, timeout }
    private let started: ContinuousClock.Instant
    private var lastRead: ContinuousClock.Instant

    init(now: ContinuousClock.Instant = ContinuousClock.now) { started = now; lastRead = now }

    mutating func recordRead(at now: ContinuousClock.Instant = ContinuousClock.now) { lastRead = now }

    func action(peerKnown: Bool, ready: Bool, at now: ContinuousClock.Instant = ContinuousClock.now) -> Action {
        let lifetime = started.duration(to: now), idle = lastRead.duration(to: now)
        if (!peerKnown && lifetime > .seconds(15)) || (!ready && lifetime > .seconds(60)) || (ready && idle > .seconds(45)) {
            return .timeout
        }
        return ready && idle > .seconds(10) ? .ping : .none
    }
}

/// Consent gates content. Persist messages before ACK and retry unacknowledged IDs on reconnect.
public actor ChatSession {
    private let supportsAvatars: Bool
    private var avatars: AvatarExchange?
    private let attachmentDirectory: URL?
    private var attachments: AttachmentEngine?
    private var pendingOffer: (AttachmentPacket, ContinuousClock.Instant)?
    private var filePump: Task<Void, Never>?
    private var filePumpID: UUID?
    private var fileEpoch: UInt64 = 0
    private var lastTransferPublish: [String: (ContinuousClock.Instant, String)] = [:]
    private let channel: NIMChannel
    private let store: ChatStore
    private let identity: DeviceIdentity
    private let event: @Sendable (SessionEvent) async -> Void
    private var peer: VerifiedPeer?
    private var approved = false
    private var remember = false
    private var remoteReady = false
    private var announced = false
    private var ended = false
    private var negotiationDeadline: ContinuousClock.Instant?
    private var pendingReactions = Set<String>()
    private var pending = Set<String>()
    private var receivingText = 0
    private var readEnabled = true
    private var timer: Task<Void, Never>?
    private var deadlines = SessionDeadlines()
    private var isReady: Bool { approved && remoteReady && !ended }

    public init(stream: any ByteStream, identity: DeviceIdentity, nickname: String, initiator: Bool,
                store: ChatStore, attachmentDirectory: URL? = nil, avatars: Bool = false, event: @escaping @Sendable (SessionEvent) async -> Void) {
        supportsAvatars = avatars
        channel = NIMChannel(stream: stream, identity: identity, nickname: nickname, initiator: initiator, avatars: avatars)
        self.store = store; self.identity = identity; self.event = event; self.attachmentDirectory = attachmentDirectory
    }

    public func run(expectedID: String? = nil, expectedRoot: Data? = nil, explicitRequest: Bool = false) async {
        timer = Task { [weak self] in
            while !Task.isCancelled {
                do { try await Task.sleep(for: .seconds(5)) } catch { return }
                await self?.tick()
            }
        }
        do {
            readEnabled = try await store.readReceiptsEnabled()
            try await channel.configureReadReceipts(readEnabled)
            let authenticated = try await channel.establish(expectedID: expectedID)
            guard !ended else { return }
            let pin = try await store.trustedRoot(peerID: authenticated.id)
            guard pin == nil || pin == authenticated.root,
                  expectedRoot == nil || (pin == expectedRoot && authenticated.root == expectedRoot) else {
                throw WozaiError.identityChanged
            }
            guard await store.claim(authenticated.id) else { throw WozaiError.busy }
            guard !ended else { await store.release(authenticated.id); return }
            peer = authenticated
            if supportsAvatars, authenticated.capabilities & 4 != 0 {
                avatars = AvatarExchange(directory: store.directory, root: authenticated.root)
            }
            if let directory = attachmentDirectory, let generation = await channel.connectionGeneration {
                attachments = try AttachmentEngine(peer: authenticated, connection: generation,
                    journal: store.directory.appendingPathComponent("attachments-v2", isDirectory: true), directory: directory)
            }
            if pin != nil || explicitRequest { try await approve(remember: true) } else { await event(.consent(authenticated)) }
            while !ended {
                let frame = try await channel.receive()
                guard !ended else { return }
                deadlines.recordRead()
                switch frame.type {
                case .ready:
                    guard !remoteReady else { throw WozaiError.protocolViolation }
                    remoteReady = true
                    try await announceReady()
                case .edit, .recall:
                    guard isReady, await channel.acceptsMutations else { throw WozaiError.protocolViolation }
                    try await store.mutate(frame, peer: authenticated, outgoing: false)
                    try await channel.send(NIMFrame(type: .ack, id: frame.id))
                    await event(.changed(authenticated.id))
                case .reaction:
                    guard isReady, await channel.acceptsEvents else { throw WozaiError.protocolViolation }
                    try await store.receiveReaction(peerID: authenticated.id, frame: frame)
                    try await channel.send(NIMFrame(type: .ack, id: frame.id))
                    await event(.changed(authenticated.id))
                case .text, .reply:
                    guard isReady else { throw WozaiError.protocolViolation }
                    if frame.type == .reply {
                        guard await channel.acceptsEvents else { throw WozaiError.protocolViolation }
                    }
                    let target = frame.reference
                    let text = NIMFrame(type: .text, id: frame.id, body: target?.value ?? frame.body, timestamp: frame.timestamp)
                    receivingText += 1
                    defer { receivingText -= 1 }
                    if try await store.saveIncoming(peerID: authenticated.id, frame: text, replyRow: target?.incomingRow ?? "") {
                        await event(.incomingText(authenticated, text))
                    }
                    try await channel.send(NIMFrame(type: .ack, id: frame.id))
                    await event(.changed(authenticated.id))
                case .ack:
                    guard isReady else { throw WozaiError.protocolViolation }
                    if pendingReactions.remove(frame.id) != nil {
                        try await store.acknowledgeReaction(peerID: authenticated.id, id: frame.id)
                        if pendingReactions.isEmpty { try await flushReactions(authenticated) }
                    } else if pending.remove(frame.id) != nil {
                        pendingSince = nil
                        try await store.acknowledgeQueued(peerID: authenticated.id, id: frame.id)
                        await drainQueue()
                        await event(.changed(authenticated.id))
                    }
                case .ping:
                    guard isReady else { throw WozaiError.protocolViolation }
                    try await channel.send(NIMFrame(type: .pong))
                case .pong:
                    guard isReady else { throw WozaiError.protocolViolation }
                    let mutations = await channel.sendsMutations
                    let supported = await channel.sendsEvents
                    let previous = await channel.textLimit
                    let limit = try await channel.handleTextCapability(frame.timestamp)
                    if !supported, await channel.sendsEvents { try await flushReactions(authenticated) }
                    if !mutations, await channel.sendsMutations {
                        await event(.mutations(authenticated.id))
                        await drainQueue()
                    }
                    if limit != previous { await drainQueue() }
                    if limit != previous { await event(.textLimit(authenticated.id, limit)) }
                    try await channel.handleReadToken(frame.timestamp)
                    try await flushReadReceipts()
                case .readReceipt:
                    guard isReady else { throw WozaiError.protocolViolation }
                    let packet = try ReadReceiptPacket.decode(frame.binary)
                    if try await channel.handleReadPacket(packet) {
                        if packet.kind == .read {
                            try await store.read(peerID: authenticated.id, ids: packet.ids)
                            try await channel.acknowledgeReadReceipt(packet)
                            await event(.changed(authenticated.id))
                        } else {
                            try await store.readAcknowledged(peerID: authenticated.id, ids: packet.ids)
                            await channel.readReceiptPersisted(packet)
                        }
                    }
                    try await flushReadReceipts()
                case .avatar:
                    guard isReady, let avatars else { throw WozaiError.protocolViolation }
                    let replies = try avatars.handle(frame.binary)
                    if avatars.changed { await event(.changed(authenticated.id)) }
                    for reply in replies { try await channel.send(reply) }
                case .attachment:
                    guard isReady else { throw WozaiError.protocolViolation }
                    if let attachments {
                        let packet = try AttachmentPacket.decode(frame.binary)
                        guard let generation = await channel.connectionGeneration, packet.connection == generation else { throw WozaiError.protocolViolation }
                        if let pendingOffer, pendingOffer.0.id == packet.id, pendingOffer.0.source == packet.source,
                           packet.fromSender && [.pause, .cancel].contains(packet.kind) {
                            self.pendingOffer = nil; await event(.attachmentOffer(nil))
                        } else if let pendingOffer, pendingOffer.0.id == packet.id, pendingOffer.0.source == packet.source,
                                  packet.kind == .status, packet.fromSender {
                            // A resume query may already be queued while consent is pending.
                        } else if packet.kind == .offer {
                            if pendingOffer != nil {
                                var rejection = packet.reply(.cancel); rejection.reason = "busy"
                                try await channel.send(rejection.frame())
                            } else {
                                pendingOffer = (packet, .now); await event(.attachmentOffer(packet.info))
                            }
                        } else {
                            try await sendPackets(attachments.handle(packet)); await publishTransfers(); startFilePump()
                        }
                    } else if let rejection = try AttachmentRejection.reply(to: frame.binary) { try await channel.send(rejection) }
                case .bye:
                    await stop()
                }
            }
        } catch { await stop(reason: error.localizedDescription) }
    }

    public func approve(remember: Bool) async throws {
        guard peer != nil, !approved, !ended else { throw WozaiError.closed }
        self.remember = remember
        approved = true
        // Consent waiting must not consume the connected heartbeat window.
        if remoteReady { deadlines.recordRead() }
        try await channel.send(NIMFrame(type: .ready))
        try await announceReady()
    }

    private func announceReady() async throws {
        guard isReady, !announced, let peer else { return }
        announced = true
        deadlines.recordRead()
        try await store.recordPeer(peer, remember: remember, localRoot: identity.root)
        guard !ended else { return }
        negotiationDeadline = .now.advanced(by: .seconds(1))
        try await channel.startTextNegotiation()
        try await channel.startReadNegotiation()
        Task { [weak self] in
            try? await Task.sleep(for: .seconds(1))
            await self?.drainQueue()
        }
        try await refreshAvatar()
        await event(.ready(peer))
        await event(.textLimit(peer.id, await channel.textLimit))
    }

    public func refreshAvatar() async throws {
        guard isReady, announced, let avatars else { return }
        for frame in avatars.announce() { try await channel.send(frame) }
    }

    public func configureReadReceipts(_ enabled: Bool) async throws {
        readEnabled = enabled
        try await channel.configureReadReceipts(enabled)
        try await flushReadReceipts()
    }
    public func observedMessages(peerID: String, ids: [String]) async throws -> Bool {
        guard readEnabled, isReady, peer?.id == peerID, await channel.readReceiptsActive else { return false }
        try await store.observed(peerID: peerID, ids: ids)
        try await flushReadReceipts()
        return true
    }
    private func flushReadReceipts() async throws {
        guard isReady, readEnabled, let peer, await channel.readReceiptsActive else { return }
        let ids = try await store.pendingReads(peerID: peer.id)
        try await channel.sendReadReceipts(ids)
    }

    public func sendFile(_ url: URL, mime: String = "application/octet-stream") async throws -> String {
        guard isReady, let attachments else { throw WozaiError.closed }
        let (id, packets) = try attachments.offer(url, mime: mime)
        try await sendPackets(packets); await publishTransfers(); startFilePump()
        return id
    }
    public func acceptFile(_ id: String, accept: Bool) async throws {
        guard isReady, let offer = pendingOffer?.0, offer.id == id, let attachments else { throw WozaiError.closed }
        pendingOffer = nil
        if accept { try await sendPackets(attachments.handle(offer)) }
        else { var rejected = offer.reply(.cancel); rejected.reason = "rejected"; try await sendPackets([rejected]) }
        await event(.attachmentOffer(nil)); await publishTransfers(); startFilePump()
    }
    public func controlFile(_ id: String, cancel: Bool = false, resume: Bool = false) async throws {
        guard isReady, let attachments else { throw WozaiError.closed }
        fileEpoch &+= 1
        try await sendPackets(resume ? attachments.resume(id) : attachments.pause(id, cancel: cancel))
        await publishTransfers(force: true); startFilePump()
    }
    public func transfers() throws -> [AttachmentRecord] { try attachments?.records() ?? [] }
    private func sendPackets(_ packets: [AttachmentPacket]) async throws {
        let epoch = fileEpoch
        for packet in packets {
            guard isReady, fileEpoch == epoch else { return }
            try await channel.send(packet.frame())
        }
    }
    private func publishTransfers(force: Bool = false) async {
        guard let attachments else { return }
        var latest: [String: AttachmentRecord] = [:]
        for record in attachments.drainNotices() { latest[record.id] = record }
        for record in latest.values {
            let now = ContinuousClock.now, previous = lastTransferPublish[record.id]
            if force || previous == nil || previous?.1 != record.state || previous!.0.duration(to: now) >= .milliseconds(100) {
                lastTransferPublish[record.id] = (now, record.state)
                try? await store.registerPhotoReceipt(record)
                await event(.transfer(record))
            }
        }
    }
    private func startFilePump() {
        guard isReady, filePump == nil, attachments?.canPump == true else { return }
        let id = UUID(); filePumpID = id
        filePump = Task { [weak self] in
            while await self?.pumpFiles() == true { await Task.yield() }
            await self?.finishFilePump(id)
        }
    }
    private func pumpFiles() async -> Bool {
        guard isReady, let attachments, attachments.canPump else { return false }
        do { let packets = try attachments.pump(); try await sendPackets(packets); await publishTransfers(); return !packets.isEmpty }
        catch { await stop(reason: error.localizedDescription); return false }
    }
    private func finishFilePump(_ id: UUID) { if filePumpID == id { filePump = nil; filePumpID = nil; startFilePump() } }

    // An automatic reconnect can submit a quoted draft before the first PONG arrives.
    private func canSendEvent() async throws -> Bool {
        while isReady, let deadline = negotiationDeadline, ContinuousClock.now < deadline {
            if await channel.sendsEvents { return true }
            try await Task.sleep(for: .milliseconds(25))
        }
        guard isReady else { throw WozaiError.closed }
        return await channel.sendsEvents
    }

    private func flushReactions(_ peer: VerifiedPeer) async throws {
        for frame in try await store.queuedReactions(peer) {
            guard pendingReactions.count < 32 else { return }
            if pendingReactions.insert(frame.id).inserted { try await channel.send(frame) }
        }
    }

    public func react(to message: ChatMessage, emoji: String, fallback: String) async throws {
        guard isReady, let peer, peer.id == message.peerID else { throw WozaiError.closed }
        guard try await canSendEvent() else { return try await sendText(fallback) }
        guard pendingReactions.count < 32 else { throw WozaiError.busy }
        guard !message.recalled else { throw WozaiError.invalidText }
        let frame = try await store.toggle(message, emoji: emoji, root: peer.root)
        pendingReactions.insert(frame.id)
        await event(.changed(peer.id))
        do { try await channel.send(frame) }
        catch { await stop(reason: error.localizedDescription); throw error }
    }

    private var draining = false
    private var drainRequested = false
    private var pendingSince: ContinuousClock.Instant?

    public func drainQueue() async {
        guard announced, isReady, let peer, pending.isEmpty else { return }
        if draining { drainRequested = true; return }
        draining = true
        defer { draining = false }
        do {
            repeat {
                drainRequested = false
                guard let frame = try await store.nextQueued(peer, events: channel.sendsEvents,
                    mutations: channel.sendsMutations, limit: channel.textLimit) else { continue }
                guard isReady else { return }
                pending.insert(frame.id)
                pendingSince = .now
                try await channel.send(frame)
                if frame.type == .text || frame.type == .reply {
                    try await store.setOutgoingStatus(peerID: peer.id, id: frame.id, status: .sent)
                }
                await event(.changed(peer.id))
            } while drainRequested && pending.isEmpty
        } catch { await stop(reason: error.localizedDescription) }
    }

    public func change(_ message: ChatMessage, replacement: String?) async throws {
        guard isReady, let peer, peer.id == message.peerID, message.outgoing, await channel.sendsMutations
        else { throw WozaiError.closed }
        let frame = NIMFrame(type: replacement == nil ? .recall : .edit, id: UUID().uuidString.lowercased(),
                             body: message.id + (replacement ?? ""), timestamp: UInt64(Date().timeIntervalSince1970 * 1000))
        _ = try frame.encoded(textLimit: await channel.textLimit)
        try await store.mutate(frame, peer: peer, outgoing: true)
        await event(.changed(peer.id))
        await drainQueue()
    }

    public func sendText(_ text: String, replyRow: String = "") async throws {
        guard isReady, let peer else { throw WozaiError.closed }
        if !replyRow.isEmpty { _ = try await canSendEvent() }
        let frame = NIMFrame(type: .text, id: UUID().uuidString.lowercased(), body: text,
                             timestamp: UInt64(Date().timeIntervalSince1970 * 1000))
        _ = try frame.encoded(textLimit: await channel.textLimit)
        try await store.saveOutgoing(peerID: peer.id, frame: frame, replyRow: replyRow, root: peer.root)
        await event(.changed(peer.id))
        await drainQueue()
    }

    private func tick() async {
        guard !ended else { return }
        if let pendingSince, pendingSince.duration(to: .now) > .seconds(30) {
            await stop(reason: WozaiError.timeout.localizedDescription)
            return
        }
        if let pendingOffer, pendingOffer.1.duration(to: .now) > .seconds(50) {
            try? await acceptFile(pendingOffer.0.id, accept: false)
        }
        switch deadlines.action(peerKnown: peer != nil, ready: isReady) {
        case .timeout:
            await stop(reason: WozaiError.timeout.localizedDescription)
        case .ping:
            do { try await channel.send(NIMFrame(type: .ping)) } catch { await stop(reason: error.localizedDescription) }
        case .none: break
        }
    }

    public func stop(reason: String? = nil) async {
        guard !ended else { return }
        ended = true
        timer?.cancel(); timer = nil
        fileEpoch &+= 1; filePump?.cancel(); filePump = nil; filePumpID = nil; pendingOffer = nil
        var closedReason = reason
        do { try attachments?.disconnect() } catch { closedReason = error.localizedDescription }
        await publishTransfers(force: true)
        await channel.close()
        if let peer {
            for id in pending { try? await store.setOutgoingStatus(peerID: peer.id, id: id, status: .unconfirmed) }
            pending.removeAll()
            await store.release(peer.id)
            await event(.changed(peer.id))
        }
        await event(.closed(closedReason))
    }

    public func decline() async {
        guard !ended, peer != nil, !approved else { return }
        let deadline = Task { [weak self] in
            do { try await Task.sleep(for: .seconds(1)) } catch { return }
            await self?.stop()
        }
        try? await channel.send(NIMFrame(type: .bye))
        deadline.cancel()
        await stop()
    }

    public func yieldIfIdle() async -> Bool {
        guard !Task.isCancelled, isReady, pending.isEmpty, pendingReactions.isEmpty, receivingText == 0, pendingOffer == nil,
              attachments?.hasActiveTransfer != true else { return false }
        await stop()
        return true
    }
}
