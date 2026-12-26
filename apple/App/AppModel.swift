import Foundation
import Network
import Observation
import UniformTypeIdentifiers
import WozaiCore

enum ProfileAvatarStorage {
    private static func file(createDirectory: Bool = false) throws -> URL {
        let directory = try FileManager.default.url(for: .applicationSupportDirectory, in: .userDomainMask,
                                                     appropriateFor: nil, create: createDirectory)
            .appendingPathComponent("NearbyIM", isDirectory: true)
        if createDirectory { try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true) }
        return directory.appendingPathComponent("profile-avatar.jpg")
    }

    static func load() -> Data? {
        guard let url = try? file(), let size = try? url.resourceValues(forKeys: [.fileSizeKey]).fileSize,
              size > 0, size <= 1_048_576 else { return nil }
        return try? Data(contentsOf: url)
    }

    static func save(_ data: Data) throws { try data.write(to: file(createDirectory: true), options: .atomic) }

    static func remove() throws {
        do { try FileManager.default.removeItem(at: file()) }
        catch let error as CocoaError where error.code == .fileNoSuchFile {}
    }
}

@MainActor @Observable
final class ConversationDraft {
    var text = ""
    var loaded = false
}

@MainActor @Observable
final class AppModel {
    enum ConnectionState: Equatable { case idle, connecting, awaitingConsent, connected }
    struct Notice: Identifiable { let id = UUID(); let message: String }
    struct ConversationOpening: Equatable { let peerID: String; let generation: UUID }
    private struct DeferredText: Equatable {
        let peerID: String
        let root: Data
        let body: String
        let draft: String
        let replyRow: String
        let deadline: ContinuousClock.Instant
    }

    var sharedItem: SharedItem?
    var shareRecipient: Conversation?

    func loadShare() {
        guard initialized, sharedItem == nil else { return }
        do { sharedItem = try SharedItem.next() } catch { show(error) }
    }

    private(set) var submittingShare = false

    func cancelShare() {
        guard let item = sharedItem, !submittingShare else { return }
        do {
            for file in item.files { try FileManager.default.removeItem(at: file.deletingLastPathComponent()) }
            try FileManager.default.removeItem(at: item.marker)
            item.removeIfEmpty()
            sharedItem = nil
            shareRecipient = nil
            loadShare()
        } catch { show(error) }
    }

    func submitShare(_ item: SharedItem, to recipient: Conversation, generation: UUID) async {
        guard !submittingShare, sharedItem?.id == item.id, shareRecipient?.id == recipient.id,
              token == generation, activePeer?.id == recipient.id, activePeer?.root == recipient.root,
              connectionState == .connected, let session else { return }
        submittingShare = true
        fileSubmissionCount += 1
        defer { submittingShare = false; fileSubmissionCount -= 1; scheduleAutomaticConnection() }
        do {
            if !item.text.isEmpty {
                try await session.sendText(item.text)
                try Data().write(to: item.marker, options: .atomic)
            }
            for url in item.files {
                guard token == generation, connectionState == .connected else { throw WozaiError.closed }
                let type = try url.resourceValues(forKeys: [.contentTypeKey]).contentType
                _ = try await session.sendFile(url, mime: type?.preferredMIMEType ?? "application/octet-stream")
                // Keep queued sources available for resume but never submit them twice.
                try Data().write(to: url.deletingLastPathComponent().appendingPathComponent(".queued"), options: .atomic)
            }
            try FileManager.default.removeItem(at: item.marker)
            item.removeIfEmpty()
            sharedItem = nil
            shareRecipient = nil
            loadShare()
        } catch {
            if let remaining = try? SharedItem.read(item.id) { sharedItem = remaining }
            show(error)
        }
    }

    var initialized = false
    var startupError: String?
    var identity: DeviceIdentity?
    var nickname = UserDefaults.standard.string(forKey: "nickname") ?? "NearbyIM"
    #if os(iOS)
    @ObservationIgnored var onIncoming: ((VerifiedPeer, NIMFrame) -> Void)?
    #endif
    var profileAvatar: Data?
    var savingProfileAvatar = false
    var conversations: [Conversation] = []
    var nearby: [DiscoveredPeer] = []
    var bluetoothNearby: [BLEPrivatePeer] = []
    var bluetoothEnabled = false
    var bluetoothStatus = "stopped"
    @ObservationIgnored private var bluetooth: BluetoothPrivateRadio?
    @ObservationIgnored private var bluetoothConnecting = false
    var addresses: [String] = []
    var discoveryEnabled = false
    var networkError: String?
    var connectionPath = LocalPathSnapshot.unavailable
    private var transferPaths: [String: LocalPathSnapshot] = [:]
    var connectionState = ConnectionState.idle
    var textLimit = TextLimits.legacy
    var readReceiptsEnabled = true
    var readSettingSaving = false
    @ObservationIgnored private var readPolicyRevision: UInt64 = 0
    var activePeer: VerifiedPeer?
    var consent: VerifiedPeer?
    private(set) var openedConversation: ConversationOpening?
    private(set) var connectingPeerID: String?
    private(set) var privateStatus: String?
    private var deferredText: DeferredText?
    private(set) var lastDeferredSend: ConversationOpening?
    var notice: Notice?
    private var fileConsent = AttachmentConsent()
    var fileOffer: AttachmentInfo? { fileConsent.pending }
    var fileOfferToken: UUID { fileConsent.token }
    var fileOfferPresentation: AttachmentConsent.Prompt? { fileConsent.prompt }
    var transfers: [String: AttachmentRecord] = [:]
    var revision: [String: UInt64] = [:]
    var receiveFolderName = String(localized: "Documents / Received files")
    @ObservationIgnored private var fileLeases = Set<URL>()
    var busy: Bool { connectionState != .idle }

    @ObservationIgnored private var foreground = true
    @ObservationIgnored private var viewedConversation: Conversation?
    @ObservationIgnored private var automaticTask: Task<Void, Never>?
    @ObservationIgnored private var automaticTaskID: UUID?
    @ObservationIgnored private var deferredExpiry: Task<Void, Never>?
    @ObservationIgnored private var automaticAttempts = 0
    @ObservationIgnored private var automaticPaused = false
    @ObservationIgnored private var automaticAttempt = false
    @ObservationIgnored private var navigateOnReady = false
    @ObservationIgnored private var outgoingBluetoothID: UUID?
    @ObservationIgnored private var fileSubmissionCount = 0
    @ObservationIgnored private var bluetoothHints = UserDefaults.standard.dictionary(forKey: "private-bluetooth-hints") as? [String: String] ?? [:]
    @ObservationIgnored private var store: ChatStore?
    @ObservationIgnored private var discovery: LANDiscovery?
    @ObservationIgnored private var session: ChatSession?
    @ObservationIgnored private var stream: (any ByteStream)?
    @ObservationIgnored private var connectionTask: Task<Void, Never>?
    @ObservationIgnored private var token = UUID()
    private struct DraftWrite { let id: UUID; let task: Task<Void, Never> }
    @ObservationIgnored private var draftWrites: [String: DraftWrite] = [:]
    @ObservationIgnored private var drafts: [String: ConversationDraft] = [:]
    @ObservationIgnored private var refreshTask: Task<Void, Never>?
    @ObservationIgnored private var changedPeers = Set<String>()

    init(store: ChatStore? = nil) { self.store = store }

    func bootstrap() async {
        guard !initialized else { return }
        do {
            let identity = try IdentityKeychain.loadOrCreate()
            let directory = try FileManager.default.url(for: .applicationSupportDirectory, in: .userDomainMask, appropriateFor: nil, create: true).appendingPathComponent("NearbyIM", isDirectory: true)
            profileAvatar = ProfileAvatarStorage.load()
            store = try ChatStore(url: directory.appendingPathComponent("chat.sqlite"))
            readReceiptsEnabled = try await store!.readReceiptsEnabled()
            self.identity = identity
            bluetooth = BluetoothPrivateRadio(peers: { [weak self] peers in
                Task { @MainActor in
                    guard let self, self.bluetoothEnabled else { return }
                    self.bluetoothNearby = peers
                    self.scheduleAutomaticConnection()
                }
            }, incoming: { [weak self] incoming in
                Task { @MainActor in
                    guard let self, self.bluetoothEnabled, self.foreground, !self.busy, !incoming.isClosed else { incoming.close(); return }
                    self.open(incoming, expectedID: nil, initiator: false)
                }
            }, status: { [weak self] status in
                Task { @MainActor in self?.bluetoothStatus = status }
            })
            discovery = LANDiscovery(peers: { [weak self] peers in
                Task { @MainActor in
                    guard let self, self.discoveryEnabled else { return }
                    self.nearby = peers
                    self.scheduleAutomaticConnection()
                }
            }, incoming: { [weak self] incoming in
                Task { @MainActor in
                    guard let self, self.discoveryEnabled, self.foreground, !self.busy else { incoming.close(); return }
                    self.open(incoming, expectedID: nil, initiator: false)
                }
            }, state: { [weak self] addresses, error in
                Task { @MainActor in self?.addresses = addresses; self?.networkError = error }
            })
            initialized = true
            startupError = nil
            #if os(iOS)
            setDiscovery(true)
            setBluetooth(true)
            #else
            setDiscovery(UserDefaults.standard.bool(forKey: "private-lan-reception"))
            setBluetooth(UserDefaults.standard.bool(forKey: "private-bluetooth-reception"))
            #endif
            await refreshConversations()
        } catch { startupError = error.localizedDescription }
    }

    func setDiscovery(_ enabled: Bool) {
        guard let identity, let discovery else { return }
        discoveryEnabled = enabled
        UserDefaults.standard.set(enabled, forKey: "private-lan-reception")
        networkError = nil
        if enabled && foreground { discovery.start(id: identity.id, nickname: nickname) }
        else { discovery.stop(); nearby = []; addresses = [] }
        if !enabled && automaticAttempt && stream is NWByteStream { disconnect() }
        scheduleAutomaticConnection()
    }

    func reconnectDiscovery() { if discoveryEnabled { setDiscovery(true) } }

    func setBluetooth(_ enabled: Bool) {
        bluetoothEnabled = enabled
        UserDefaults.standard.set(enabled, forKey: "private-bluetooth-reception")
        if enabled && foreground { bluetooth?.start(name: nickname) }
        else {
            bluetooth?.stop(); bluetoothNearby = []
            if stream is BLEByteStream || bluetoothConnecting { disconnect() }
        }
        scheduleAutomaticConnection()
    }
    func connect(_ peer: BLEPrivatePeer) { connectBluetooth(peer) }

    private func connectBluetooth(_ peer: BLEPrivatePeer, contact: Conversation? = nil) {
        guard foreground, !busy, let bluetooth else { return }
        token = UUID(); let attempt = token; connectionState = .connecting; bluetoothConnecting = true
        connectingPeerID = contact?.id
        automaticAttempt = contact != nil
        connectionTask = Task {
            do {
                let connected = try await bluetooth.connect(peer.id)
                guard token == attempt, foreground, bluetoothEnabled else { connected.close(); return }
                connectionState = .idle; bluetoothConnecting = false
                open(connected, expectedID: contact?.id, initiator: true, expectedRoot: contact?.root,
                     explicitRequest: contact == nil, bluetoothID: peer.id)
            } catch {
                guard token == attempt else { return }
                handle(.closed(String(localized: "Bluetooth connection failed. Keep both apps open and try again.")), generation: attempt)
            }
        }
    }

    func connect(_ peer: DiscoveredPeer) {
        open(NWByteStream(endpoint: peer.endpoint), expectedID: peer.claimedID, initiator: true, explicitRequest: true)
    }

    func connect(host: String, port: String) {
        do {
            guard let number = UInt16(port), number > 0 else { throw WozaiError.protocolViolation }
            let host = host.trimmingCharacters(in: .whitespacesAndNewlines)
            open(try NWByteStream(host: host, port: number), expectedID: nil, initiator: true)
        } catch { show(error) }
    }

    private func open(_ stream: any ByteStream, expectedID: String?, initiator: Bool, expectedRoot: Data? = nil,
                      explicitRequest: Bool = false, bluetoothID: UUID? = nil) {
        guard foreground, !busy, let identity, let store else { stream.close(); return }
        token = UUID()
        let generation = token
        self.stream = stream
        connectingPeerID = expectedID
        automaticAttempt = expectedRoot != nil
        navigateOnReady = initiator && !automaticAttempt
        outgoingBluetoothID = bluetoothID
        connectionPath = stream is BLEByteStream ? .bluetoothLE : .unavailable
        (stream as? NWByteStream)?.observePath { [weak self] path in
            Task { @MainActor in
                guard let self, self.token == generation, self.stream != nil else { return }
                self.connectionPath = path
            }
        }
        connectionState = .connecting
        connectionTask = Task {
            do {
                if let network = stream as? NWByteStream { try await network.start() }
                guard token == generation else { stream.close(); return }
                let directory = try receiveFolder()
                let session = ChatSession(stream: stream, identity: identity, nickname: nickname, initiator: initiator,
                    store: store, attachmentDirectory: directory, event: { [weak self] event in await self?.handle(event, generation: generation) })
                self.session = session
                await session.run(expectedID: expectedID, expectedRoot: expectedRoot, explicitRequest: explicitRequest)
            } catch {
                guard token == generation else { return }
                handle(.closed(error.localizedDescription), generation: generation)
            }
        }
    }

    private func handle(_ event: SessionEvent, generation: UUID) {
        guard token == generation else {
            // Durable history changes survive session retirement; connection events stay fenced.
            if case .changed(let peer) = event { changed(peer) }
            if case .transfer(let record) = event { transfers[record.key] = record }
            return
        }
        switch event {
        case .consent(let peer): activePeer = peer; consent = peer; connectionState = .awaitingConsent
        case .ready(let peer):
            textLimit = TextLimits.legacy
            activePeer = peer; consent = nil; connectionState = .connected
            if navigateOnReady { openedConversation = ConversationOpening(peerID: peer.id, generation: generation) }
            if let outgoingBluetoothID {
                bluetoothHints[peer.id] = outgoingBluetoothID.uuidString
                UserDefaults.standard.set(bluetoothHints, forKey: "private-bluetooth-hints")
            }
            connectingPeerID = nil
            automaticAttempts = 0
            privateStatus = nil
            changed(peer.id)
            if let deferredText { Task { await sendDeferred(deferredText, peer: peer, generation: generation) } }
        case .textLimit(let peer, let limit):
            if activePeer?.id == peer { textLimit = limit }
        case .changed(let peer): changed(peer)
        case .incomingText(let peer, let frame):
            #if os(iOS)
            if !isViewing(peerID: peer.id) { onIncoming?(peer, frame) }
            #endif
        case .attachmentOffer(let info): fileConsent.replace(info)
        case .transfer(let record):
            SharedItem.releaseSource(record)
            if connectionPath.kind != .unavailable { transferPaths[record.key] = connectionPath }
            transfers[record.key] = record
            scheduleAutomaticConnection()
        case .closed(let error):
            let quiet = automaticAttempt
            let outgoingRequest = navigateOnReady && connectionState == .connecting
            bluetoothConnecting = false
            textLimit = TextLimits.legacy
            connectionPath = .unavailable
            session = nil; stream = nil; activePeer = nil; consent = nil; fileConsent.replace(nil); connectionState = .idle
            connectingPeerID = nil; automaticAttempt = false; outgoingBluetoothID = nil
            if quiet {
                if error == WozaiError.identityChanged.localizedDescription || error == nil {
                    automaticPaused = true
                    cancelDeferred(keepNotice: true)
                }
                privateStatus = error ?? String(localized: "The other device ended the request.")
            } else if let error { notice = Notice(message: error) }
            else if outgoingRequest { privateStatus = String(localized: "The other device ended the request.") }
            scheduleAutomaticConnection()
        }
    }

    func approve(remember: Bool, generation expected: UUID? = nil) {
        guard expected == nil || token == expected, connectionState == .awaitingConsent, let session else { return }
        connectionState = .connecting
        consent = nil
        navigateOnReady = true
        let generation = token
        Task {
            do { try await session.approve(remember: remember) }
            catch { guard token == generation else { return }; await session.stop(reason: error.localizedDescription) }
        }
    }

    func declineConsent(generation: UUID) {
        guard generation == token, consent != nil, let session else { return }
        consent = nil
        Task { await session.decline() }
    }

    func fileError(_ error: Error) { show(error) }
    private func bookmark(_ url: URL) throws -> Data {
        #if os(macOS)
        return try url.bookmarkData(options: .withSecurityScope, includingResourceValuesForKeys: nil, relativeTo: nil)
        #else
        return try url.bookmarkData(options: .minimalBookmark, includingResourceValuesForKeys: nil, relativeTo: nil)
        #endif
    }
    private func resolve(_ data: Data) throws -> URL {
        var stale = false
        #if os(macOS)
        let options: URL.BookmarkResolutionOptions = [.withSecurityScope, .withoutUI]
        #else
        let options: URL.BookmarkResolutionOptions = [.withoutUI]
        #endif
        return try URL(resolvingBookmarkData: data, options: options, relativeTo: nil, bookmarkDataIsStale: &stale)
    }
    func accessFile(_ url: URL) {
        guard !fileLeases.contains(url) else { return }
        let key = "source-bookmark:" + url.absoluteString
        do {
            let resolved = try UserDefaults.standard.data(forKey: key).map(resolve) ?? url
            if resolved.startAccessingSecurityScopedResource() {
                fileLeases.insert(resolved)
                UserDefaults.standard.set(try bookmark(resolved), forKey: key)
            }
        } catch { show(error) }
    }
    private func receiveFolder() throws -> URL {
        let defaults = UserDefaults.standard
        let url = try defaults.data(forKey: "receive-folder").map(resolve)
            ?? FileManager.default.urls(for: .documentDirectory, in: .userDomainMask)[0].appendingPathComponent("Received files", isDirectory: true)
        if !fileLeases.contains(url), url.startAccessingSecurityScopedResource() { fileLeases.insert(url) }
        try FileManager.default.createDirectory(at: url, withIntermediateDirectories: true)
        receiveFolderName = url.lastPathComponent
        return url
    }
    func chooseReceiveFolder(_ url: URL) {
        guard !busy else { return }
        let accessed = url.startAccessingSecurityScopedResource()
        defer { if accessed { url.stopAccessingSecurityScopedResource() } }
        do { UserDefaults.standard.set(try bookmark(url), forKey: "receive-folder"); receiveFolderName = url.lastPathComponent }
        catch { show(error) }
    }
    func sendFiles(_ urls: [URL], peerID: String, generation: UUID) {
        guard token == generation, activePeer?.id == peerID, connectionState == .connected,
              let session, urls.count <= 256 else { return }
        fileSubmissionCount += 1
        Task {
            defer { fileSubmissionCount -= 1; scheduleAutomaticConnection() }
            do {
                for url in urls {
                    guard token == generation, activePeer?.id == peerID else { return }
                    accessFile(url)
                    let type = try url.resourceValues(forKeys: [.contentTypeKey]).contentType
                    _ = try await session.sendFile(url, mime: type?.preferredMIMEType ?? "application/octet-stream")
                }
            } catch { show(error) }
        }
    }
    func decideFile(_ accept: Bool, expected: UUID) {
        guard let session, let offer = fileConsent.take(expected: expected) else { return }
        Task { do { try await session.acceptFile(offer.id, accept: accept) } catch { show(error) } }
    }
    func fileControl(_ id: String, cancel: Bool = false, resume: Bool = false) {
        guard let session else { return }
        Task {
            do {
                if resume, let record = transfers.values.first(where: { $0.id == id && $0.outgoing }) { accessFile(record.path) }
                try await session.controlFile(id, cancel: cancel, resume: resume)
            } catch { show(error) }
        }
    }
    func loadTransfers(_ contact: Conversation) async {
        guard let store else { return }
        let journal = store.directory.appendingPathComponent("attachments-v2", isDirectory: true)
        let peer = VerifiedPeer(id: contact.id, nickname: contact.nickname, root: contact.root, capabilities: 3)
        do {
            let records = try await Task.detached {
                try AttachmentEngine(peer: peer, connection: String(repeating: "0", count: 64), journal: journal, directory: journal).records()
            }.value
            for record in records where transfers[record.key] == nil {
                try await store.registerPhotoReceipt(record)
                if transfers[record.key] == nil { transfers[record.key] = record }
            }
        } catch { show(error) }
    }

    func isPhotoRead(_ record: AttachmentRecord) async -> Bool {
        (try? await store?.isPhotoRead(record)) == true
    }

    func dismissConsent() { if connectionState == .awaitingConsent { disconnect() } }

    func disconnect() {
        automaticPaused = true
        automaticTask?.cancel(); automaticTask = nil; automaticTaskID = nil
        cancelDeferred(keepNotice: true)
        bluetoothConnecting = false
        token = UUID()
        connectionPath = .unavailable
        let previous = session
        connectionTask?.cancel(); connectionTask = nil
        stream?.close(); stream = nil; session = nil
        consent = nil; activePeer = nil; fileConsent.replace(nil); connectionState = .idle
        connectingPeerID = nil; automaticAttempt = false; outgoingBluetoothID = nil
        Task { await previous?.stop() }
    }

    func showConversation(_ contact: Conversation) {
        guard viewedConversation?.id != contact.id || viewedConversation?.root != contact.root ||
              viewedConversation?.remembered != contact.remembered else { return }
        viewedConversation = contact
        #if os(iOS)
        MobileMessageNotifications.clear(contact.id)
        #endif
        automaticAttempts = 0
        automaticPaused = false
        privateStatus = nil
        scheduleAutomaticConnection()
    }

    func clearViewedConversation(peerID: String? = nil) {
        guard peerID == nil || viewedConversation?.id == peerID else { return }
        let previous = viewedConversation?.id
        viewedConversation = nil
        automaticTask?.cancel(); automaticTask = nil; automaticTaskID = nil
        cancelDeferred()
        if previous != nil, automaticAttempt, connectionState == .connecting, connectingPeerID == previous { disconnect() }
    }

    func retryAutomaticConnection(_ contact: Conversation) {
        showConversation(contact)
        if !hasAutomaticRoute(contact) { setDiscovery(true) }
        automaticAttempts = 0
        automaticPaused = false
        privateStatus = nil
        scheduleAutomaticConnection()
    }

    func hasAutomaticRoute(_ contact: Conversation) -> Bool {
        contact.remembered && (discoveryEnabled || (bluetoothEnabled && bluetoothHints[contact.id] != nil))
    }

    private enum AutomaticRoute {
        case lan(DiscoveredPeer), bluetooth(BLEPrivatePeer)
    }

    private func availableRoutes(_ contact: Conversation) -> [AutomaticRoute] {
        var routes: [AutomaticRoute] = []
        if discoveryEnabled, let peer = nearby.first(where: { $0.claimedID == contact.id }) { routes.append(.lan(peer)) }
        if bluetoothEnabled, let hint = bluetoothHints[contact.id],
           let peer = bluetoothNearby.first(where: { $0.id.uuidString == hint }) { routes.append(.bluetooth(peer)) }
        return routes
    }

    private func scheduleAutomaticConnection() {
        guard foreground, !automaticPaused, automaticTask == nil, automaticAttempts < 4,
              let contact = viewedConversation, contact.remembered,
              activePeer?.id != contact.id, connectionState == .idle || connectionState == .connected,
              !availableRoutes(contact).isEmpty else { return }
        let delay = automaticAttempts == 0 ? ((identity?.id ?? "") > contact.id ? 1_200 : 150) :
            ((1_000 << automaticAttempts) + Int.random(in: 200...700))
        let attemptID = UUID()
        automaticTaskID = attemptID
        automaticTask = Task { [weak self] in
            do { try await Task.sleep(for: .milliseconds(delay)) } catch { return }
            guard let self else { return }
            defer {
                if self.automaticTaskID == attemptID { self.automaticTask = nil; self.automaticTaskID = nil }
            }
            guard self.viewedConversation?.id == contact.id, self.viewedConversation?.root == contact.root,
                  self.activePeer?.id != contact.id, self.foreground, !self.automaticPaused else { return }
            let routes = self.availableRoutes(contact)
            guard !routes.isEmpty else { return }
            let route = routes[self.automaticAttempts % routes.count]
            if self.connectionState == .connected {
                guard self.fileSubmissionCount == 0, let session = self.session,
                      await session.yieldIfIdle(), !Task.isCancelled, self.automaticTaskID == attemptID,
                      self.viewedConversation?.id == contact.id else { return }
            }
            guard self.connectionState == .idle, !Task.isCancelled else { return }
            self.automaticAttempts += 1
            switch route {
            case .lan(let peer):
                self.open(NWByteStream(endpoint: peer.endpoint), expectedID: contact.id, initiator: true, expectedRoot: contact.root)
            case .bluetooth(let peer): self.connectBluetooth(peer, contact: contact)
            }
        }
    }

    func hasDeferredSend(to peerID: String) -> Bool { deferredText?.peerID == peerID }

    func queueText(_ body: String, draft: String, to contact: Conversation, replyRow: String = "") {
        guard foreground, viewedConversation?.id == contact.id, hasAutomaticRoute(contact), deferredText == nil,
              TextLimits.canSend(body, limit: TextLimits.legacy) else { return }
        let request = DeferredText(peerID: contact.id, root: contact.root, body: body, draft: draft, replyRow: replyRow,
                                   deadline: ContinuousClock.now.advanced(by: .seconds(60)))
        deferredText = request
        deferredExpiry = Task { [weak self] in
            do { try await Task.sleep(until: request.deadline, clock: .continuous) } catch { return }
            if self?.deferredText == request { self?.cancelDeferred(keepNotice: true) }
        }
        if automaticAttempts >= 4 || automaticPaused { retryAutomaticConnection(contact) }
        else { scheduleAutomaticConnection() }
    }

    func cancelDeferred(keepNotice: Bool = false) {
        if deferredText != nil, keepNotice { privateStatus = String(localized: "Message kept in your draft.") }
        deferredExpiry?.cancel(); deferredExpiry = nil; deferredText = nil
    }

    private func sendDeferred(_ request: DeferredText, peer: VerifiedPeer, generation: UUID) async {
        guard deferredText == request, token == generation, foreground, viewedConversation?.id == peer.id,
              peer.id == request.peerID, peer.root == request.root, request.deadline > .now,
              draftState(peerID: peer.id).text == request.draft else { return }
        cancelDeferred()
        if await send(request.body, peerID: peer.id, replyRow: request.replyRow), draftState(peerID: peer.id).text == request.draft {
            saveDraft(peerID: peer.id, text: "")
            lastDeferredSend = ConversationOpening(peerID: peer.id, generation: UUID())
        }
    }

    func path(for record: AttachmentRecord) -> LocalPathSnapshot {
        if activePeer?.id == record.peerID, ["sending", "receiving", "publishing", "awaiting_saved"].contains(record.state) {
            return connectionPath
        }
        return transferPaths[record.key] ?? .unavailable
    }

    var networkDiagnostics: String {
        let version = Bundle.main.object(forInfoDictionaryKey: "WOZAI_VERSION") as? String ?? "unknown"
        return "diagnostics_schema=1\nendpoint=apple\nversion=\(version)\nprotocol=NIM4\n" +
            "connection_state=\(connectionState)\nend_to_end_encrypted=\(connectionState == .connected)\n" +
            connectionPath.diagnostics
    }

    func setReadReceiptsEnabled(_ enabled: Bool) async {
        guard let store, !readSettingSaving else { return }
        readSettingSaving = true
        defer { readSettingSaving = false }
        readPolicyRevision &+= 1
        readReceiptsEnabled = false
        do {
            try await session?.configureReadReceipts(false)
            try await store.setReadReceiptsEnabled(enabled)
            readReceiptsEnabled = enabled
            try await session?.configureReadReceipts(enabled)
        } catch { notice = Notice(message: error.localizedDescription) }
    }
    func observedMessages(peerID: String, ids: [String]) async -> Bool {
        guard readReceiptsEnabled, foreground, let store else { return false }
        do {
            if let session, activePeer?.id == peerID { return try await session.observedMessages(peerID: peerID, ids: ids) }
            else { try await store.observed(peerID: peerID, ids: ids); return true }
        } catch { notice = Notice(message: error.localizedDescription); return false }
    }
    func resume() {
        foreground = true
        if !automaticPaused && automaticAttempts >= 4 { automaticAttempts = 0 }
        reconnectDiscovery()
        if bluetoothEnabled { bluetooth?.start(name: nickname) }
        scheduleAutomaticConnection()
    }

    func suspend() async {
        foreground = false
        discovery?.stop()
        nearby = []; addresses = []
        bluetooth?.stop(); bluetoothNearby = []
        let wasPaused = automaticPaused
        disconnect()
        automaticPaused = wasPaused
        try? await beginDraftFlush().value
    }

    func messages(peerID: String, before: MessageCursor? = nil) async -> [ChatMessage] {
        await messagePage(peerID: peerID, before: before).messages
    }

    func messagePage(peerID: String, before: MessageCursor? = nil) async -> MessagePage {
        do { return try await store?.messagePage(peerID: peerID, before: before) ?? MessagePage(messages: [], hasEarlier: false) }
        catch is CancellationError { return MessagePage(messages: [], hasEarlier: false) }
        catch { show(error); return MessagePage(messages: [], hasEarlier: false) }
    }

    func draftState(peerID: String) -> ConversationDraft {
        if let cached = drafts[peerID] { return cached }
        let state = ConversationDraft()
        drafts[peerID] = state
        return state
    }

    func loadDraft(peerID: String) async {
        let state = draftState(peerID: peerID)
        guard !state.loaded else { return }
        let saved = (try? await store?.draft(peerID: peerID)) ?? ""
        // A second window may have completed loading and started editing during the await.
        guard !state.loaded else { return }
        state.text = saved
        state.loaded = true
    }

    func saveDraft(peerID: String, text: String) {
        guard text.utf8.count <= TextLimits.draft else { notice = Notice(message: String(localized: "That edit exceeds the draft budget. The previous draft is unchanged; send large text as a file.")); return }
        if deferredText?.peerID == peerID, deferredText?.draft != text { cancelDeferred() }
        let state = draftState(peerID: peerID)
        state.text = text
        state.loaded = true
        let previous = draftWrites[peerID]?.task
        previous?.cancel()
        let id = UUID()
        let store = self.store
        let task = Task.detached { [weak self] in
            // Keep canceled writes in the chain so a late SQLite write cannot overwrite newer text.
            await previous?.value
            let failure: Error?
            do {
                try await Task.sleep(for: .milliseconds(400))
                try Task.checkCancellation()
                try await store?.saveDraft(peerID: peerID, text: text)
                try Task.checkCancellation()
                failure = nil
            } catch is CancellationError { return } catch { failure = error }
            // Persistence must finish without waiting for the main actor during AppKit termination.
            Task { @MainActor [weak self] in
                guard let self, self.draftWrites[peerID]?.id == id else { return }
                self.draftWrites[peerID] = nil
                if let failure { self.show(failure) }
            }
        }
        draftWrites[peerID] = DraftWrite(id: id, task: task)
    }

    func beginDraftFlush() -> Task<Void, Error> {
        let writes = draftWrites.values.map(\.task)
        draftWrites.removeAll()
        for write in writes { write.cancel() }
        let snapshot = drafts.compactMap { id, draft in draft.loaded ? (id, draft.text) : nil }
        let store = self.store
        let flush = Task.detached {
            // Drain writes already inside SQLite before committing the latest snapshots.
            for write in writes { await write.value }
            guard let store else { return }
            for (id, text) in snapshot { try await store.saveDraft(peerID: id, text: text) }
        }
        let id = UUID(), peers = snapshot.map(\.0)
        let barrier = Task.detached { [weak self] () -> Void in
            // Canceling a later debounce must not bypass this durable flush.
            _ = try? await flush.value
            Task { @MainActor [weak self] in
                guard let self else { return }
                for peerID in peers where self.draftWrites[peerID]?.id == id {
                    self.draftWrites[peerID] = nil
                }
            }
        }
        for peerID in peers { draftWrites[peerID] = DraftWrite(id: id, task: barrier) }
        return flush
    }

    func anchor(peerID: String, row: String) async -> MessageCursor? {
        do { return try await store?.anchor(peerID: peerID, row: row) }
        catch { show(error); return nil }
    }

    func react(_ message: ChatMessage, emoji: String, quote: String) async {
        guard connectionState == .connected, activePeer?.id == message.peerID, let session else { return }
        do { try await session.react(to: message, emoji: emoji, fallback: QuotedText.compose(emoji, replyingTo: quote)) }
        catch { show(error) }
    }

    func send(_ text: String, peerID: String, replyRow: String = "") async -> Bool {
        guard connectionState == .connected, activePeer?.id == peerID, let session else { return false }
        do { try await session.sendText(text, replyRow: replyRow); return true } catch { show(error); return false }
    }

    #if os(iOS)
    func isViewing(peerID: String) -> Bool { foreground && viewedConversation?.id == peerID }

    func hasConversation(_ peerID: String) async -> Bool {
        if !conversations.contains(where: { $0.id == peerID }) { await refreshConversations() }
        return conversations.contains(where: { $0.id == peerID })
    }

    func markNotificationRead(peerID: String, id: String) async {
        guard readReceiptsEnabled, let store else { return }
        do {
            try await store.observed(peerID: peerID, ids: [id])
            if activePeer?.id == peerID { _ = try await session?.observedMessages(peerID: peerID, ids: [id]) }
        } catch { show(error) }
    }
    #endif

    func deleteText(_ message: ChatMessage) async -> Bool {
        guard let store else { return false }
        do {
            try await store.deleteText(message)
            changed(message.peerID)
            return true
        } catch { show(error); return false }
    }

    func openConversation(_ peerID: String) {
        openedConversation = ConversationOpening(peerID: peerID, generation: UUID())
    }

    func forwardText(_ text: String, to contact: Conversation) async -> Bool {
        await loadDraft(peerID: contact.id)
        guard conversations.contains(where: { $0.id == contact.id && $0.root == contact.root }) else { return false }
        guard await appendToDraft(text, peerID: contact.id) else { return false }
        openConversation(contact.id)
        return true
    }

    func appendToDraft(_ text: String, peerID: String) async -> Bool {
        await loadDraft(peerID: peerID)
        let previous = draftState(peerID: peerID).text
        let combined = previous.isEmpty ? text : previous + "\n\n" + text
        guard combined.utf8.count <= TextLimits.draft else {
            notice = Notice(message: String(localized: "That edit exceeds the draft budget. The previous draft is unchanged; send large text as a file."))
            return false
        }
        saveDraft(peerID: peerID, text: combined)
        return true
    }

    func updateNickname(_ name: String) {
        guard !busy, !name.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty,
              name.unicodeScalars.count <= 32, name.utf8.count <= 128,
              !name.unicodeScalars.contains(where: { $0.value <= 31 || (127...159).contains($0.value) }) else {
            notice = Notice(message: String(localized: "Use a device name of at most 32 Unicode code points and 128 UTF-8 bytes.")); return
        }
        nickname = name
        UserDefaults.standard.set(name, forKey: "nickname")
        reconnectDiscovery()
    }

    func verify(_ peer: VerifiedPeer, generation: UUID) async {
        guard token == generation, activePeer == peer, connectionState == .connected, let identity else { return }
        do { try await store?.markVerified(peer, localRoot: identity.root); await refreshConversations() }
        catch { show(error) }
    }

    var verificationGeneration: UUID { token }

    func forget(_ contact: Conversation) async {
        clearViewedConversation(peerID: contact.id)
        if activePeer?.id == contact.id || connectingPeerID == contact.id { disconnect() }
        bluetoothHints.removeValue(forKey: contact.id)
        UserDefaults.standard.set(bluetoothHints, forKey: "private-bluetooth-hints")
        do { try await store?.forget(peerID: contact.id); await refreshConversations() } catch { show(error) }
    }

    private func refreshConversations() async {
        guard let identity, let store else { return }
        do { conversations = try await store.conversations(localRoot: identity.root) } catch { show(error) }
    }

    private func changed(_ id: String) {
        scheduleAutomaticConnection()
        changedPeers.insert(id)
        guard refreshTask == nil else { return }
        refreshTask = Task {
            try? await Task.sleep(for: .milliseconds(100))
            let ids = changedPeers
            changedPeers.removeAll()
            for id in ids { revision[id, default: 0] &+= 1 }
            await refreshConversations()
            refreshTask = nil
            if let next = changedPeers.first { changed(next) }
        }
    }

    func show(_ error: Error) { notice = Notice(message: error.localizedDescription) }
}

enum QuotedText {
    static func split(_ text: String) -> (quote: String, body: String)? {
        guard text.hasPrefix("> "), let separator = text.range(of: "\n\n"),
              separator.upperBound < text.endIndex else { return nil }
        let line = text[..<separator.lowerBound]
        guard (3...242).contains(line.utf16.count), !line.contains(where: \.isNewline) else { return nil }
        return (String(line.dropFirst(2)), String(text[separator.upperBound...]))
    }

    static func preview(_ text: String) -> String {
        let source = split(text)?.body ?? text
        let line = source.split(whereSeparator: \.isNewline)
            .lazy.map { $0.trimmingCharacters(in: .whitespaces) }.first { !$0.isEmpty } ?? ""
        let prefix = line.unicodeScalars.prefix(64)
        return String(prefix) + (prefix.count < line.unicodeScalars.count ? "…" : "")
    }

    static func compose(_ text: String, replyingTo quote: String?) -> String {
        guard let quote, !quote.isEmpty else { return text }
        return "> \(quote)\n\n\(text)"
    }
}

// Only the share extension writes here. A marker is published after the copies finish.
struct SharedItem: Identifiable {
    let id: URL
    let text: String
    let files: [URL]
    var marker: URL { id.appendingPathComponent("ready") }

    static func next() throws -> SharedItem? {
        let fm = FileManager.default
        guard let root = fm.containerURL(forSecurityApplicationGroupIdentifier: "group.dev.ghost.wozai.apple") else { return nil }
        let inbox = root.appendingPathComponent("Inbox")
        guard fm.fileExists(atPath: inbox.path) else { return nil }
        let folders = try fm.contentsOfDirectory(at: inbox, includingPropertiesForKeys: [.creationDateKey])
        let ready = folders.filter {
            UUID(uuidString: $0.lastPathComponent) != nil && fm.fileExists(atPath: $0.appendingPathComponent("ready").path)
        }
        guard let folder = ready.min(by: {
            ((try? $0.resourceValues(forKeys: [.creationDateKey]).creationDate) ?? .distantPast) <
            ((try? $1.resourceValues(forKeys: [.creationDateKey]).creationDate) ?? .distantPast)
        }) else { return nil }
        return try read(folder)
    }

    func removeIfEmpty() {
        let fm = FileManager.default
        if (try? fm.contentsOfDirectory(atPath: id.path))?.isEmpty == true { try? fm.removeItem(at: id) }
    }

    static func releaseSource(_ record: AttachmentRecord) {
        let fm = FileManager.default
        guard record.outgoing, ["saved", "canceled"].contains(record.state),
              let root = fm.containerURL(forSecurityApplicationGroupIdentifier: "group.dev.ghost.wozai.apple") else { return }
        let directory = record.path.deletingLastPathComponent()
        let folder = directory.deletingLastPathComponent()
        guard folder.deletingLastPathComponent().resolvingSymlinksInPath().path == root.appendingPathComponent("Inbox").resolvingSymlinksInPath().path,
              UUID(uuidString: folder.lastPathComponent) != nil, Int(directory.lastPathComponent) != nil,
              fm.fileExists(atPath: directory.appendingPathComponent(".queued").path) else { return }
        try? fm.removeItem(at: directory)
        SharedItem(id: folder, text: "", files: []).removeIfEmpty()
    }

    static func read(_ folder: URL) throws -> SharedItem {
        let fm = FileManager.default
        let text = try String(contentsOf: folder.appendingPathComponent("ready"), encoding: .utf8)
        let directories = try fm.contentsOfDirectory(at: folder, includingPropertiesForKeys: nil)
            .filter { Int($0.lastPathComponent) != nil && !fm.fileExists(atPath: $0.appendingPathComponent(".queued").path) }
            .sorted { $0.lastPathComponent.localizedStandardCompare($1.lastPathComponent) == .orderedAscending }
        let files = try directories.flatMap { try fm.contentsOfDirectory(at: $0, includingPropertiesForKeys: nil) }
        return SharedItem(id: folder, text: text, files: files)
    }
}
