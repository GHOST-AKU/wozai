import SwiftUI
import WozaiCore
#if DEBUG
import os
private let timelineLog = Logger(subsystem: "dev.ghost.wozai.apple", category: "Timeline")
#endif
#if os(macOS)
import AppKit
#else
import UIKit
#endif

@MainActor
struct ChatDetailView: View {
    @Environment(AppModel.self) private var model
    @Environment(\.findNearby) private var findNearby
    @Environment(\.scenePhase) private var scenePhase
    @Environment(\.palette) private var palette
    #if os(macOS)
    @Environment(\.controlActiveState) private var controlActiveState
    #endif
    @State private var readVisible = Set<String>()
    @State private var readVisibility = ReadVisibility()
    private var readUnobscured: Bool {
        !searching && !clearing && !cancelBatch && !safety && !details && !forget && !emoji && messageAction == nil && deletion == nil && editing == nil && recalling == nil && model.consent == nil && model.fileOfferPresentation == nil && model.notice == nil
    }
    private var readForeground: Bool {
        #if os(macOS)
        scenePhase == .active && controlActiveState == .key && model.readReceiptsEnabled && readUnobscured
        #else
        scenePhase == .active && model.readReceiptsEnabled && readUnobscured
        #endif
    }

    let contact: Conversation
    var showsTabletHeader = false
    @State private var messages: [ChatMessage] = []
    @State private var hasEarlier = false
    private var draft: String {
        get { model.draftState(peerID: contact.id).text }
        nonmutating set { model.saveDraft(peerID: contact.id, text: newValue) }
    }
    private var draftLoaded: Bool { model.draftState(peerID: contact.id).loaded }
    @State private var before: MessageCursor?
    @State private var sending = false
    @State private var safety = false
    @State private var reply: String?
    @State private var replyRow = ""
    @State private var searching = false
    @State private var clearing = false
    @State private var cancelBatch = false
    @State private var jumpRow: String?
    @State private var editing: ChatMessage?
    @State private var recalling: ChatMessage?
    @State private var replacement = ""
    @State private var deletion: ChatMessage?
    @State private var deletedRows = Set<String>()
    @State private var messageAction: MessageAction?
    @State private var details = false
    @State private var emoji = false
    @State private var forget = false
    @State private var loaded = false
    @State private var displayedPage: MessageCursor?
    @State private var followingLatest = true
    @State private var hasNewMessages = false
    @State private var needsLatestRefresh = false
    @State private var forceLatest = false
    @State private var refreshRequest = 0
    @State private var pageRevision = 0
    @State private var pendingScroll = false
    @State private var userScrolling = false
    @State private var scrollInteraction = 0
    @State private var latestVisible = true
    @FocusState private var composerFocused: Bool
    private var connected: Bool { model.connectionState == .connected && model.activePeer?.id == contact.id }
    private var queued: Bool { model.hasDeferredSend(to: contact.id) }
    private var canReconnect: Bool { contact.remembered }
    private var sendLabel: LocalizedStringKey { connected ? "Send" : "Send when connected" }
    private var limit: Int { connected ? model.textLimit : TextLimits.legacy }
    private var composed: String { QuotedText.compose(draft, replyingTo: reply) }
    private var tooLong: Bool { composed.utf8.count > limit }
    private var canReply: Bool { draftLoaded && (connected || canReconnect) && !queued && !sending }
    private var latestLabel: LocalizedStringKey { hasNewMessages ? "New messages" : "Latest messages" }
    private var refreshKey: String { contact.id + ":" + String(model.revision[contact.id, default: 0]) + ":" + String(before?.sequence ?? 0) + ":" + String(refreshRequest) }
    private var attachments: [(key: String, value: AttachmentRecord)] {
        guard before == nil else { return [] }
        return Array(model.transfers.filter { $0.value.peerID == contact.id && $0.value.root == contact.root }
            .sorted { ($0.value.info.time, $0.key) < ($1.value.info.time, $1.key) }.suffix(50))
    }

    var body: some View {
        timeline
        .background(palette.paper)
        #if os(iOS)
        .modifier(MobileChatInput(draft: Binding(get: { draft }, set: { draft = $0 }), showsEmoji: $emoji) { composer })
        .onChange(of: composerFocused) { _, focused in
            if focused { emoji = false }
        }
        #else
        .safeAreaInset(edge: .bottom, spacing: 0) { composer }
        #endif
        .onChange(of: model.lastDeferredSend) { _, send in
            if send?.peerID == contact.id { reply = nil }
        }
        .onChange(of: attachments.map { $0.key }) { previous, next in
            guard !Set(next).subtracting(previous).isEmpty, before == nil else { return }
            if followingLatest && !userScrolling { pendingScroll = true; pageRevision &+= 1 }
            else { hasNewMessages = true }
        }
        .navigationTitle(contact.nickname)
        #if os(iOS)
        .modifier(PrivateRequestInset())
        .navigationBarTitleDisplayMode(.inline)
        #endif
        .toolbar {
            #if os(iOS)
            if showsTabletHeader {
                ToolbarItem(placement: .principal) { tabletHeader }
            }
            #endif
            ToolbarItem(placement: .primaryAction) {
                Menu {
                    Button("Search messages and files", systemImage: "magnifyingglass") { searching = true }
                    if connected { BatchFileMenu(contact: contact, confirming: $cancelBatch) }
                    Button("Clear conversation", systemImage: "trash", role: .destructive) { clearing = true }
                    Button("Conversation details", systemImage: "info.circle") { readVisibility = ReadVisibility(); details = true }
                    Button("Safety code", systemImage: "lock.shield") { readVisibility = ReadVisibility(); safety = true }.disabled(!connected)
                    if connected { Button("Disconnect", systemImage: "xmark.circle") { model.disconnect() } }
                    if contact.remembered { Button("Forget device", systemImage: "person.crop.circle.badge.minus", role: .destructive) { readVisibility = ReadVisibility(); forget = true } }
                } label: { Label("Conversation actions", systemImage: "ellipsis.circle") }
                .accessibilityIdentifier("conversationActions")
            }
        }
        .sheet(isPresented: $searching) { HistorySearch(peerID: contact.id) }
        .confirmationDialog("Clear conversation", isPresented: $clearing) {
            Button("Clear conversation", role: .destructive) {
                Task {
                    if await model.clearHistory(contact) {
                        messages = []
                        reply = nil
                        replyRow = ""
                        jumpRow = nil
                        showLatest()
                    }
                }
            }
        } message: { Text("Remove local messages, drafts and finished transfer history? Saved files and active transfers will stay.") }
        .confirmationDialog("Cancel all transfers", isPresented: $cancelBatch) {
            Button("Cancel all transfers", role: .destructive) {
                model.controlFiles(model.batchFiles(contact).filter { $0.state != "failed" }, cancel: true)
            }
        }
        .task(id: contact.id + String(model.selectedHit?.id ?? 0)) {
            guard let hit = model.selectedHit, hit.peerID == contact.id else { return }
            let cursor = await model.anchor(peerID: contact.id, row: hit.row)
            guard !Task.isCancelled else { return }
            model.selectedHit = nil
            if let cursor {
                followingLatest = false
                jumpRow = hit.row
                before = cursor
                if displayedPage == cursor {
                    pendingScroll = true
                    pageRevision &+= 1
                }
            } else { model.show(WozaiError.missingMessage) }
        }
        .task(id: refreshKey) {
            let loaded = await model.messagePage(peerID: contact.id, before: before)
            guard !Task.isCancelled else { return }
            applyPage(loaded)
        }
        .task(id: contact.id + (readForeground ? ":reads-on" : ":reads-off")) {
            readVisibility = ReadVisibility()
            guard readForeground else { return }
            while !Task.isCancelled {
                do { try await Task.sleep(for: .milliseconds(250)) } catch { return }
                let ids = readVisibility.update(peer: contact.id, visible: readVisible, foreground: readForeground && !userScrolling && !pendingScroll)
                if !ids.isEmpty, !(await model.observedMessages(peerID: contact.id, ids: ids)) { readVisibility.retry(ids) }
            }
        }
        .onDisappear { readVisible.removeAll(); readVisibility = ReadVisibility() }
        #if os(iOS)
        .onAppear { model.showConversation(contact) }
        .onDisappear { model.clearViewedConversation(peerID: contact.id) }
        .onChange(of: contact.remembered) { _, _ in model.showConversation(contact) }
        #endif
        .task(id: contact.id) {
            await model.loadDraft(peerID: contact.id)
            await model.loadTransfers(contact)
        }
        #if os(iOS)
        .navigationDestination(isPresented: $safety) { safetyPage }
        #else
        .sheet(isPresented: $safety) { NavigationStack { safetyPage } }
        #endif
        .sheet(item: $editing) { message in
            NavigationStack {
                TextEditor(text: $replacement).padding().frame(minWidth: 260, minHeight: 160)
                    .navigationTitle("Edit message")
                    .toolbar {
                        ToolbarItem(placement: .cancellationAction) { Button("Cancel") { editing = nil } }
                        ToolbarItem(placement: .confirmationAction) {
                            Button("Save") {
                                let value = replacement
                                editing = nil
                                Task { await model.changeText(message, to: value) }
                            }.disabled(!connected || !model.canMutate || replacement == message.body ||
                                        !TextLimits.canSend(replacement, limit: limit))
                        }
                    }
            }
        }
        .alert("Recall message", isPresented: Binding(get: { recalling != nil }, set: { if !$0 { recalling = nil } }),
               presenting: recalling) { message in
            Button("Recall message", role: .destructive) { Task { await model.changeText(message, to: nil) } }
            Button("Cancel", role: .cancel) {}
        } message: { _ in Text("Saved copies and notifications may remain.") }
        .sheet(item: $messageAction) { MessageActionPage(action: $0) }
        .alert("Delete message?", isPresented: Binding(get: { deletion != nil }, set: { if !$0 { deletion = nil } }),
               presenting: deletion) { message in
            Button("Delete message", role: .destructive) {
                Task {
                    if await model.deleteText(message) {
                        deletedRows.insert(message.rowID)
                        messages.removeAll { $0.rowID == message.rowID }
                        if !message.outgoing { readVisible.remove(message.id) }
                    }
                }
            }
            Button("Cancel", role: .cancel) {}
        } message: { _ in Text("This removes the message from this device only.") }
        .sheet(isPresented: $details) { ConversationDetailsView(contact: contact) }
        #if os(macOS)
        .sheet(isPresented: $emoji) {
            EmojiPicker(draft: Binding(get: { draft }, set: { draft = $0 }))
        }
        #endif
        .confirmationDialog("Forget this device?", isPresented: $forget) {
            Button("Forget device", role: .destructive) { Task { await model.forget(contact) } }
            Button("Cancel", role: .cancel) {}
        } message: { Text("The connection will end. Chat history stays on this device.") }
    }

    #if os(iOS)
    private var tabletHeader: some View {
        HStack(spacing: 8) {
            ContactPicture(contact: contact, size: 34, connected: connected)
            VStack(alignment: .leading, spacing: 2) {
                Text(verbatim: contact.nickname).font(.headline).lineLimit(1)
                Group {
                    if connected { Label("End-to-end encrypted", systemImage: "lock.fill") }
                    else { Text("Not connected") }
                }
                .font(.caption).foregroundStyle(.secondary).lineLimit(1)
            }
        }
        .accessibilityElement(children: .combine)
    }
    #endif

    @ViewBuilder private var safetyPage: some View {
        if let peer = model.activePeer, peer.id == contact.id {
            SafetyView(peer: peer, generation: model.verificationGeneration)
        } else {
            ContentUnavailableView("Not connected", systemImage: "wifi.slash")
        }
    }

    private var timeline: some View {
        let revision = pageRevision
        return ScrollViewReader { proxy in
            ScrollView {
                // The bounded 200-row page gives scroll targets exact positions during burst inserts.
                VStack(spacing: 12) {
                    if hasEarlier, let first = messages.first {
                        Button("Earlier messages") { followingLatest = false; before = first.cursor }
                            .id("earlier")
                    }
                    if !loaded { ProgressView() }
                    else if messages.isEmpty && attachments.isEmpty {
                        ContentUnavailableView("No messages yet", systemImage: "bubble.left", description: Text("Send a greeting when the devices are connected."))
                    }
                    let entries = timelineEntries
                    ForEach(Array(entries.enumerated()), id: \.element.id) { index, entry in
                        if index == 0 || !Calendar.current.isDate(entries[index - 1].time, inSameDayAs: entry.time) {
                            MessageDayLabel(date: entry.time)
                        }
                        switch entry {
                        case .text(let message):
                            MessageBubble(message: message, jump: {
                                let row = message.replyRow
                                if messages.contains(where: { $0.rowID == row }) {
                                    followingLatest = false
                                    proxy.scrollTo(row, anchor: .center)
                                } else {
                                    Task {
                                        if let cursor = await model.anchor(peerID: contact.id, row: row) {
                                            followingLatest = false
                                            jumpRow = row
                                            before = cursor
                                        } else { model.show(WozaiError.missingMessage) }
                                    }
                                }
                            }, visibilityChanged: { visible in
                                if visible { readVisible.insert(message.id) } else { readVisible.remove(message.id) }
                            }, menu: TextMessageMenu(text: message.body, canReply: canReply, canReact: connected && !sending && !queued,
                                reply: { quote in emoji = false; reply = quote; replyRow = message.rowID; composerFocused = true },
                                react: { quote, emoji in Task { await model.react(message, emoji: emoji, quote: quote) } },
                                forward: { messageAction = .forward(message.body) },
                                delete: { deletion = message },
                                select: { messageAction = .select(message.body) },
                                edit: mutable(message) ? { replacement = message.body; editing = message } : nil,
                                recall: mutable(message) ? { recalling = message } : nil))
                            .id(message.rowID)
                        case .file(_, let record):
                            AttachmentBubble(record: record, previewWillAppear: {
                                if followingLatest && !userScrolling {
                                    pendingScroll = true
                                    pageRevision &+= 1
                                }
                            }, visibilityChanged: { visible in
                                if visible { readVisible.insert(record.id) } else if !record.outgoing { readVisible.remove(record.id) }
                            })
                        }
                    }
                    Color.clear.frame(height: 1).id("latest")
                        .onGeometryChange(for: TailObservation.self) { geometry in
                            let frame = geometry.frame(in: .scrollView)
                            let viewport = geometry.bounds(of: .scrollView)?.size ?? .zero
                            let height = viewport.height
                            #if DEBUG
                            timelineLog.debug("tail top=\(Double(frame.minY), privacy: .public) bottom=\(Double(frame.maxY), privacy: .public) viewport=\(Double(height), privacy: .public) revision=\(revision, privacy: .public)")
                            #endif
                            return TailObservation(visible: height > 0 && frame.minY >= 0 && frame.maxY <= height + 24, revision: revision, viewport: viewport)
                        } action: { observation in
                            guard observation.revision == pageRevision else { return }
                            latestVisible = observation.visible
                            guard loaded, observation.viewport.height > 0 else { return }
                            // File prompts, thumbnails and keyboard layout can displace the tail.
                            // Detach only when the reader actually scrolls away.
                            if followingLatest && before == nil && !userScrolling && !observation.visible { pendingScroll = true }
                            if pendingScroll && !userScrolling {
                                if before != nil {
                                    pendingScroll = false
                                    if let row = jumpRow {
                                        jumpRow = nil
                                        proxy.scrollTo(row, anchor: .center)
                                    } else if let first = messages.first { proxy.scrollTo(first.rowID, anchor: .top) }
                                } else if observation.visible {
                                    pendingScroll = false
                                    followingLatest = true
                                } else {
                                    // Geometry observation runs after the current page has measured its targets.
                                    proxy.scrollTo("latest", anchor: .bottom)
                                }
                            } else { updateFollowing() }
                        }
                }
                .frame(maxWidth: 820)
                .padding(.horizontal, 16).padding(.vertical, 12)
                .frame(maxWidth: .infinity)
            }
            .accessibilityIdentifier("messageTimeline")
            .contentShape(Rectangle())
            .scrollDismissesKeyboard(.immediately)
            .scrollBounceBehavior(.always, axes: .vertical)
            .modifier(UserScrollObserver(began: {
                #if os(iOS)
                // Release the composer when a genuine scroll starts, even if the timeline is re-anchoring.
                composerFocused = false
                UIApplication.shared.sendAction(#selector(UIResponder.resignFirstResponder), to: nil, from: nil, for: nil)
                #endif
                readVisibility = ReadVisibility()
                if !userScrolling { scrollInteraction &+= 1 }
                userScrolling = true; pendingScroll = false; forceLatest = false; followingLatest = false
            }, ended: {
                readVisibility = ReadVisibility()
                userScrolling = false; updateFollowing()
            }))
            .overlay(alignment: .bottomTrailing) {
                if !followingLatest || before != nil || hasNewMessages {
                    Button(action: showLatest) {
                        Image(systemName: "arrow.down").font(.body.weight(.semibold))
                            .frame(minWidth: 30, minHeight: 30)
                    }
                    .buttonStyle(.bordered)
                    .buttonBorderShape(.circle)
                    .accessibilityLabel(latestLabel)
                    .accessibilityIdentifier("jumpToLatest")
                    .padding()
                }
            }
        }
    }

    private var timelineEntries: [PrivateTimelineEntry] {
        // Preserve local insertion order for text, even when a remote clock is wrong.
        var filesAfterIndex: [Int: [PrivateTimelineEntry]] = [:]
        for (key, attachment) in attachments {
            let index = messages.lastIndex { $0.timestamp <= attachment.info.time } ?? -1
            filesAfterIndex[index, default: []].append(.file(key, attachment))
        }
        return filesAfterIndex[-1, default: []] + messages.enumerated().flatMap { index, message in
            [.text(message)] + filesAfterIndex[index, default: []]
        }
    }

    private func updateFollowing() {
        guard loaded, before == nil, !pendingScroll, !userScrolling else { return }
        followingLatest = latestVisible
        if latestVisible && hasNewMessages {
            if needsLatestRefresh { showLatest() }
            else { hasNewMessages = false }
        }
    }

    private func applyPage(_ result: MessagePage) {
        let page = result.messages.filter { !deletedRows.contains($0.rowID) }
        let pageChanged = displayedPage != before
        if loaded, before == nil, (!followingLatest || userScrolling), !forceLatest {
            // Keep the existing rows at the same offsets and append newer rows below them.
            let updates = Dictionary(uniqueKeysWithValues: page.map { ($0.rowID, $0) })
            let tail = messages.last?.cursor.sequence ?? 0
            let newer = page.filter { $0.cursor.sequence > tail }
            hasNewMessages = hasNewMessages || !newer.isEmpty
            messages = messages.map { updates[$0.rowID] ?? $0 }
            if messages.count + newer.count <= 400 { messages.append(contentsOf: newer) }
            else { needsLatestRefresh = true }
        } else {
            let tailChanged = !loaded || pageChanged || forceLatest || messages.last?.rowID != page.last?.rowID
            messages = page
            hasEarlier = result.hasEarlier
            if before == nil {
                followingLatest = true; hasNewMessages = false; needsLatestRefresh = false; forceLatest = false
                if tailChanged { pendingScroll = true; pageRevision &+= 1 }
            } else if pageChanged {
                pendingScroll = true; pageRevision &+= 1
            }
        }
        let displayedIncoming = messages.filter { !$0.outgoing }.map(\.id) +
            attachments.compactMap { $0.value.outgoing ? nil : $0.value.id }
        readVisible.formIntersection(Set(displayedIncoming))
        displayedPage = before
        loaded = true
    }

    private func showLatest() {
        forceLatest = true; followingLatest = true; hasNewMessages = false
        before = nil
        refreshRequest += 1
    }

    private var composer: some View {
        VStack(alignment: .leading, spacing: 6) {
            if let item = model.sharedItem, let recipient = model.shareRecipient,
               recipient.id == contact.id, recipient.root == contact.root {
                SharedItemReview(item: item, recipient: recipient)
            }
            if let reply {
                MessageReplyPreview(quote: reply) { self.reply = nil }
                    .disabled(queued || sending)
            }
            if queued {
                HStack(alignment: .firstTextBaseline) {
                    Label("Waiting to send · Still on this device", systemImage: "clock")
                        .foregroundStyle(.secondary)
                    Spacer(minLength: 8)
                    Button("Cancel") { model.cancelDeferred(keepNotice: true) }
                }.font(.footnote)
            } else if !connected {
                HStack(alignment: .firstTextBaseline) {
                    Group {
                        if model.connectingPeerID == contact.id { Label("Connecting…", systemImage: "arrow.triangle.2.circlepath") }
                        else if let state = model.privateStatus { Text(verbatim: state) }
                        else { Label("Not connected · Draft stays here", systemImage: "wifi.slash") }
                    }.foregroundStyle(.secondary)
                    Spacer(minLength: 8)
                    #if os(iOS)
                    if model.connectingPeerID == contact.id {
                        Button("Cancel") { model.disconnect() }
                    } else if contact.remembered {
                        if canReconnect {
                            Button("Reconnect") { model.retryAutomaticConnection(contact) }
                        } else {
                            Button("Enable auto-connect") { model.retryAutomaticConnection(contact) }
                        }
                    } else { Button("Find nearby devices", action: findNearby) }
                    #else
                    Button("Find nearby devices", action: findNearby)
                    #endif
                }.font(.caption)
            }
            if tooLong {
                Text("This draft exceeds the connection limit. Shorten it or send a file. Your draft is preserved.")
                    .font(.caption).foregroundStyle(.red)
            }
            HStack(alignment: .bottom, spacing: 6) {
                AttachmentControls(peerID: contact.id)
                TextField("Message", text: Binding(get: { draft }, set: { draft = $0 }), axis: .vertical)
                    .lineLimit(1...5)
                    .textFieldStyle(.plain)
                    .padding(.horizontal, 14).padding(.vertical, 10)
                    .frame(minHeight: 44)
                    .background(.thinMaterial, in: RoundedRectangle(cornerRadius: 22))
                    #if os(iOS)
                    .overlay {
                        RoundedRectangle(cornerRadius: 22, style: .continuous)
                            .strokeBorder(composerFocused ? palette.tint : Color(uiColor: .separator),
                                          lineWidth: composerFocused ? 1.5 : 0.5)
                    }
                    #else
                    .overlay { RoundedRectangle(cornerRadius: 22).strokeBorder(.quaternary) }
                    #endif
                    .focused($composerFocused)
                    .disabled(!draftLoaded)
                    .accessibilityIdentifier("composer")
                #if os(iOS)
                MobileEmojiButton(isOpen: emoji) {
                    if emoji {
                        emoji = false
                        composerFocused = true
                    } else {
                        composerFocused = false
                        emoji = true
                    }
                }.disabled(!draftLoaded)
                #else
                Button {
                    composerFocused = false
                    emoji = true
                } label: {
                    Label("Emoji", systemImage: "face.smiling").labelStyle(.iconOnly)
                        .font(.title3).frame(width: 44, height: 44).contentShape(Rectangle())
                }
                .buttonStyle(.borderless).disabled(!draftLoaded)
                .accessibilityIdentifier("emojiPicker")
                #endif
                Button { Task { await send() } } label: {
                    MobileSendSymbol(title: sendLabel, connected: connected)
                }
                .buttonStyle(.borderless)
                .keyboardShortcut(.return, modifiers: .command)
                .help(sendLabel)
                .accessibilityHint(connected ? Text("Send to this device.") : Text("Queued until this device reconnects."))
                .disabled((!connected && !canReconnect) || !draftLoaded || queued || sending || draft.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty || !TextLimits.canSend(composed, limit: limit))
                .accessibilityIdentifier("sendMessage")
            }
        }
        .frame(maxWidth: 820)
        .padding(.horizontal, 12).padding(.vertical, 6)
        .frame(maxWidth: .infinity)
        .background(.bar)
    }

    private func mutable(_ message: ChatMessage) -> Bool {
        connected && model.canMutate && message.outgoing && !message.recalled && !message.queued &&
            (message.status == .delivered || message.status == .read)
    }

    private func send() async {
        guard !sending, !queued else { return }
        let snapshot = draft
        let body = composed
        guard TextLimits.canSend(body, limit: limit) else { return }
        if !connected {
            model.queueText(body, draft: snapshot, to: contact, replyRow: reply == nil ? "" : replyRow)
            return
        }
        let interaction = scrollInteraction
        sending = true
        defer { sending = false }
        if await model.send(body, peerID: contact.id, replyRow: reply == nil ? "" : replyRow) {
            if draft == snapshot { reply = nil; draft = "" }
            if interaction == scrollInteraction && !userScrolling { showLatest() }
        }
    }
}

private enum PrivateTimelineEntry: Identifiable {
    case text(ChatMessage), file(String, AttachmentRecord)

    var time: Date {
        switch self {
        case .text(let message): Date(timeIntervalSince1970: Double(message.timestamp) / 1000)
        case .file(_, let record): Date(timeIntervalSince1970: Double(record.info.time) / 1000)
        }
    }

    var id: String {
        switch self {
        case .text(let message): message.rowID
        case .file(let key, _): "file-" + key
        }
    }
}

private struct TailObservation: Equatable, Sendable {
    let visible: Bool
    let revision: Int
    let viewport: CGSize
}

@MainActor
struct UserScrollObserver: ViewModifier {
    let began: @MainActor () -> Void
    let ended: @MainActor () -> Void
    @GestureState private var dragging = false

    @ViewBuilder
    func body(content: Content) -> some View {
        if #available(iOS 18, macOS 15, *) {
            content.onScrollPhaseChange { _, phase in
                if phase == .interacting { began() }
                else if phase == .idle { ended() }
            }
        } else {
            content.simultaneousGesture(DragGesture(minimumDistance: 2).updating($dragging) { _, active, _ in
                active = true
            })
            .onChange(of: dragging) { _, active in if active { began() } else { ended() } }
        }
    }
}

@MainActor
private struct MessageBubble: View {
    @Environment(\.palette) private var palette
    let message: ChatMessage
    let jump: () -> Void
    let visibilityChanged: (Bool) -> Void
    let menu: TextMessageMenu
    private var time: Date { Date(timeIntervalSince1970: Double(message.timestamp) / 1000) }
    private var status: LocalizedStringKey {
        switch message.status {
        case .pending: return "Sending"
        case .sent: return "Sent"
        case .delivered: return "Saved on other device"
        case .read: return "Read"
        case .unconfirmed: return "Unconfirmed"
        }
    }
    private var symbol: String {
        switch message.status {
        case .pending: return "clock"
        case .sent: return "checkmark"
        case .delivered, .read: return "checkmark.circle"
        case .unconfirmed: return "questionmark.circle"
        }
    }
    var body: some View {
        HStack {
            if message.outgoing { Spacer(minLength: 48) }
            VStack(alignment: .leading, spacing: 6) {
                QuotedMessageBody(bodyText: message.recalled ? String(appLocalized: "Message recalled") : message.body, jump: message.replyRow.isEmpty ? nil : jump)
                    .onGeometryChange(for: Bool.self) { geometry in
                        let frame = geometry.frame(in: .scrollView)
                        let height = geometry.bounds(of: .scrollView)?.height ?? 0
                        return !message.outgoing && ReadVisibility.visible(top: Double(frame.minY), height: Double(frame.height), viewportHeight: Double(height))
                    } action: { visibilityChanged($0) }
                HStack(spacing: 8) {
                    Text(time, format: .dateTime.hour().minute())
                    if message.edited && !message.recalled { Text("Edited") }
                    if message.queued { Label("Pending", systemImage: "clock") }
                    else if message.outgoing && !message.edited {
                        Label(status, systemImage: symbol)
                        .symbolVariant(message.status == .read ? .fill : .none)
                        .accessibilityIdentifier("deliveryStatus")
                    }
                }
                .font(.caption2)
                .foregroundStyle(message.outgoing ? palette.ink : Color.secondary)
            }
            .modifier(MessageSurface(outgoing: message.outgoing))
            .modifier(menu)
            .modifier(BubbleReactions(values: [message.mine, message.theirs], outgoing: message.outgoing))
            .frame(maxWidth: 520, alignment: message.outgoing ? .trailing : .leading)
            if !message.outgoing { Spacer(minLength: 48) }
        }
    }
}

@MainActor
private struct ConversationDetailsView: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    let contact: Conversation

    var body: some View {
        NavigationStack {
            Form {
                Section {
                    Text(verbatim: contact.nickname)
                    if model.connectionState == .connected, let peer = model.activePeer, peer.id == contact.id {
                        Label("End-to-end encrypted", systemImage: "lock.fill").accessibilityIdentifier("readyStatus")
                        LocalPathLabel(path: model.connectionPath)
                    } else { Text("Not connected").foregroundStyle(.secondary) }
                    if contact.verified { Text("Identity verified").foregroundStyle(.secondary) }
                }
                Section {
                    ShareLink(item: model.networkDiagnostics) {
                        Label("Share connection diagnostics", systemImage: "square.and.arrow.up")
                    }
                }
            }
            .navigationTitle("Conversation details")
            .toolbar { ToolbarItem(placement: .confirmationAction) { Button("Done") { dismiss() } } }
        }
        #if os(macOS)
        .frame(minWidth: 420, minHeight: 360)
        #endif
    }
}

@MainActor
private struct SafetyView: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    let peer: VerifiedPeer
    let generation: UUID

    var body: some View {
        Form {
            Section {
                VStack(alignment: .leading, spacing: 10) {
                    Label { Text(verbatim: peer.nickname) } icon: {
                        Image(systemName: "lock.shield").foregroundStyle(.tint)
                    }
                    .font(.title2.weight(.semibold))
                    Text("Compare the entire code on both devices. An encrypted connection alone does not verify who owns the device.")
                        .font(.subheadline).foregroundStyle(.secondary)
                }
                .padding(.vertical, 8)
            }
            if let identity = model.identity, let code = try? SafetyCode.make(identity.root, peer.root) {
                VerificationQRControls(peer: peer, generation: generation)
                Section("Safety code") {
                    Text(verbatim: grouped(code)).font(.body.monospaced()).textSelection(.enabled)
                    ShareLink(item: "WOZAI-ID1:" + code) { Label("Share code", systemImage: "square.and.arrow.up") }
                }
                Section {
                    Button("Codes match") { Task { await model.verify(peer, generation: generation); dismiss() } }
                        .disabled(model.activePeer != peer || model.verificationGeneration != generation || model.connectionState != .connected)
                }
            }
        }
        .formStyle(.grouped)
        .navigationTitle("Verify identity")
        .toolbar {
            ToolbarItem(placement: .cancellationAction) {
                Button("Done") { dismiss() }.accessibilityIdentifier("safetyCodeDone")
            }
        }
        #if os(macOS)
        .frame(minWidth: 440, minHeight: 420)
        #endif
    }

    private func grouped(_ value: String) -> String {
        stride(from: 0, to: value.count, by: 8).map { offset in
            let start = value.index(value.startIndex, offsetBy: offset)
            return String(value[start..<value.index(start, offsetBy: 8)])
        }.joined(separator: " ")
    }
}
