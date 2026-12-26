import SwiftUI
import UniformTypeIdentifiers

private struct MeshReport: FileDocument {
    static var readableContentTypes: [UTType] { [.plainText] }
    var text: String
    init(text: String) { self.text = text }
    init(configuration: ReadConfiguration) throws {
        text = String(data: configuration.file.regularFileContents ?? Data(), encoding: .utf8) ?? ""
    }
    func fileWrapper(configuration: WriteConfiguration) throws -> FileWrapper {
        FileWrapper(regularFileWithContents: Data(text.utf8))
    }
}

@MainActor
struct PublicMeshView: View {
    @Environment(PublicMeshModel.self) private var model
    @Environment(\.wozaiAccent) private var accent
    #if os(macOS)
    @State private var consent = false
    #else
    @Environment(\.palette) private var palette
    @State private var emoji = false
    @FocusState private var composerFocused: Bool
    #endif
    @State private var options = false
    @State private var reply: String?
    @State private var replyID = ""
    @State private var deletion: PublicMeshModel.Message?
    @State private var messageAction: MessageAction?
    @State private var nearBottom = true
    @State private var userScrolling = false
    @State private var hasUnreadTail = false

    private var composed: String { QuotedText.compose(model.draft, replyingTo: reply.map { "\($0) 〔↩1m:\(replyID)〕" }) }
    @State private var exporting = false
    @State private var report = MeshReport(text: "")
    @State private var exportFailed = false
    var onPrivate: (() -> Void)?

    var body: some View {
        VStack(spacing: 0) {
            #if os(iOS)
            if model.failed || model.sendFailed || !model.coreAvailable ||
               model.radioCode == "ble_permission_denied" || model.radioCode == "ble_unavailable" {
                HStack {
                    Image(systemName: "exclamationmark.triangle.fill").foregroundStyle(.orange)
                    Text(verbatim: model.status)
                    Spacer(minLength: 8)
                    if model.failed { Button("Try again") { model.resume() } }
                }
                .font(.subheadline)
                .frame(maxWidth: 760)
                .padding(.horizontal, 16).padding(.vertical, 8)
            } else {
                HStack(spacing: 12) {
                    Image(systemName: "dot.radiowaves.left.and.right")
                        .font(.headline).foregroundStyle(palette.ink)
                        .frame(width: 38, height: 38).background(palette.fill, in: Circle())
                        .accessibilityHidden(true)
                    networkStatus.labelStyle(.titleOnly)
                    Spacer(minLength: 0)
                }
                .padding(12).background(.regularMaterial, in: RoundedRectangle(cornerRadius: 18))
                .frame(maxWidth: 760).padding(.horizontal, 16).padding(.vertical, 6)
            }
            #else
            ViewThatFits(in: .horizontal) {
                HStack(spacing: 12) { networkStatus; Spacer(minLength: 8); receptionButton }
                VStack(alignment: .leading, spacing: 8) { networkStatus; receptionButton }
            }
            .frame(maxWidth: 760)
            .padding(.horizontal, 16).padding(.vertical, 8)
            Divider()
            #endif
            if model.messages.isEmpty {
                ContentUnavailableView("No public messages yet", systemImage: "bubble.left.and.bubble.right",
                                       description: Text("Nearby devices can read messages sent here."))
                    .frame(maxHeight: .infinity)
            } else {
                timeline
            }
        }
        #if os(iOS)
        .background(palette.paper)
        .modifier(MobileChatInput(draft: Binding(get: { model.draft }, set: { model.draft = $0 }), showsEmoji: $emoji) { composer })
        .onChange(of: composerFocused) { _, focused in
            if focused { emoji = false }
        }
        .modifier(PrivateRequestInset())
        .mobileRootTitle("Nearby")
        .onAppear {
            model.timelineVisible = true
            MobileMessageNotifications.clear("nearby")
        }
        .onDisappear { model.timelineVisible = false }
        #else
        .safeAreaInset(edge: .bottom, spacing: 0) { composer }
        .navigationTitle("Nearby")
        #endif
        .toolbar {
            if let onPrivate {
                ToolbarItem(placement: .primaryAction) {
                    #if os(iOS)
                    ChatConnectionIndicator(action: onPrivate)
                        .accessibilityIdentifier("privateDevices")
                    #else
                    Button("Private devices", systemImage: "person.2", action: onPrivate)
                        .accessibilityIdentifier("privateDevices")
                    #endif
                }
            }
            ToolbarItem(placement: .secondaryAction) {
                Button("Nearby options", systemImage: "ellipsis.circle") { options = true }
            }
        }
        #if os(macOS)
        .confirmationDialog("Start public reception?", isPresented: $consent, titleVisibility: .visible) {
            Button("Start reception") { model.enableReception() }
            Button("Cancel", role: .cancel) {}
        } message: {
            Text("Nearby devices and relays can read these messages. Public messages are not end-to-end encrypted. Reception resumes when you reopen the app. The latest 200 messages stay only until the app quits.")
        }
        #endif
        .onChange(of: model.lastAcceptedDraft) { _, _ in reply = nil }
        .sheet(item: $messageAction) { MessageActionPage(action: $0) }
        .alert("Delete message?", isPresented: Binding(get: { deletion != nil }, set: { if !$0 { deletion = nil } }),
               presenting: deletion) { message in
            Button("Delete message", role: .destructive) { model.delete(message.id) }
            Button("Cancel", role: .cancel) {}
        } message: { _ in Text("This removes the message from this device only.") }
        .sheet(isPresented: $options) {
            NavigationStack {
                Form {
                    #if os(macOS)
                    Section {
                        Toggle("Relay public messages", isOn: Binding(get: { model.relay }, set: { model.setRelay($0) }))
                            .disabled(!model.running)
                    } footer: { Text("Relay passes public messages between nearby devices. It starts off every time.") }
                    #endif
                    Section("Temporary history") {
                        #if os(iOS)
                        Text("The latest 200 public messages stay only until the app quits.")
                        #else
                        Text("The latest 200 public messages are kept in this app session. Stopping reception preserves them until the app quits.")
                        #endif
                    }
                    Section("Public messages") {
                        Text("Nearby devices and relays can read your messages. A device passing on a message does not confirm who received it.")
                    }
                    Section {
                        LabeledContent("Transport", value: "Bluetooth")
                        LabeledContent("Direct Mesh neighbors", value: String(model.neighbors.count))
                        Button("Export diagnostics", systemImage: "square.and.arrow.up") {
                            report = MeshReport(text: model.diagnostics())
                            options = false
                            exporting = true
                        }
                    }
                }
                .navigationTitle("Nearby options")
                .toolbar { ToolbarItem(placement: .confirmationAction) { Button("Done") { options = false } } }
            }
            #if os(macOS)
            .frame(minWidth: 440, minHeight: 360)
            #endif
        }
        .fileExporter(isPresented: $exporting, document: report, contentType: .plainText,
                      defaultFilename: "nearby-mesh-\(Int(Date().timeIntervalSince1970)).txt") { result in
            if case .failure(let error) = result, (error as NSError).code != NSUserCancelledError { exportFailed = true }
        }
        .alert("Couldn’t export diagnostics", isPresented: $exportFailed) {
            Button("OK", role: .cancel) {}
        }
    }

    private var networkStatus: some View {
        VStack(alignment: .leading, spacing: 4) {
            if model.starting {
                ProgressView("Starting reception…")
            } else if model.neighbors.isEmpty || model.sendFailed {
                Text(verbatim: model.status)
            } else {
                Label("Direct connections: \(model.neighbors.count)", systemImage: "dot.radiowaves.left.and.right")
            }
            Text("Public messages · No end-to-end encryption")
                .font(.caption).foregroundStyle(.secondary)
        }
        .font(.subheadline)
    }

    #if os(macOS)
    @ViewBuilder private var receptionButton: some View {
        if model.receptionEnabled {
            Button("Stop public reception") { model.stop() }
        } else {
            Button("Start reception") { consent = true }
                .buttonStyle(.bordered).disabled(!model.coreAvailable)
        }
    }
    #endif

    private var composer: some View {
        @Bindable var model = model
        return VStack(alignment: .leading, spacing: 4) {
            if let reply { MessageReplyPreview(quote: reply) { self.reply = nil }.disabled(model.isSending) }
            if composed.utf8.count > model.bodyLimit {
                Text("Message is too long. Shorten it before sending.")
                    .font(.caption).foregroundStyle(.red)
            }
            HStack(spacing: 8) {
                #if os(iOS)
                MobileEmojiButton(isOpen: emoji) {
                    if emoji {
                        emoji = false
                        composerFocused = true
                    } else {
                        composerFocused = false
                        emoji = true
                    }
                }
                #endif
                TextField("Public message", text: $model.draft, axis: .vertical)
                    .lineLimit(1...5).textFieldStyle(.plain)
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
                    #if os(iOS)
                    .focused($composerFocused)
                    .accessibilityHint(model.running ? Text("Composes a public message") : Text(verbatim: model.status))
                    #else
                    .accessibilityHint(model.running ? Text("Composes a public message") : Text("Start public reception before sending."))
                    #endif
                Button { model.send(composed, clearingDraft: model.draft) } label: {
                    #if os(iOS)
                    MobileSendSymbol(title: "Send")
                    #else
                    Label("Send", systemImage: "arrow.up.circle.fill").labelStyle(.iconOnly).font(.system(size: 30))
                        .frame(width: 44, height: 44).contentShape(Rectangle())
                    #endif
                }.buttonStyle(.borderless).disabled(model.draft.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty || !model.canSend(composed))
            }
        }
        .frame(maxWidth: 760)
        .padding(.horizontal, 12).padding(.vertical, 6)
        .frame(maxWidth: .infinity)
        .background(.bar)
    }

    private var timeline: some View {
        let messages = model.messages
        return ScrollViewReader { proxy in
            ScrollView {
                LazyVStack(spacing: 8) {
                    ForEach(Array(messages.enumerated()), id: \.element.id) { index, message in
                        if index == 0 || !Calendar.current.isDate(messages[index - 1].time, inSameDayAs: message.time) {
                            MessageDayLabel(date: message.time)
                        }
                        publicMessage(message, proxy: proxy).id(message.id)
                    }
                    Color.clear.frame(height: 1).id("nearby-tail")
                        .onGeometryChange(for: Bool.self) { geometry in
                            guard let viewport = geometry.bounds(of: .scrollView) else { return true }
                            return geometry.frame(in: .scrollView).maxY <= viewport.height + 32
                        } action: { visible in
                            if userScrolling || visible { nearBottom = visible }
                            if visible { hasUnreadTail = false }
                        }
                }
                .frame(maxWidth: 760)
                .padding(16)
                .frame(maxWidth: .infinity)
            }
            .scrollDismissesKeyboard(.interactively)
            .modifier(UserScrollObserver(began: { userScrolling = true }, ended: { userScrolling = false }))
            .onChange(of: messages.last?.id, initial: true) { _, id in
                guard id != nil else { return }
                if nearBottom && !userScrolling { proxy.scrollTo("nearby-tail") }
                else { hasUnreadTail = true }
            }
            .overlay(alignment: .bottomTrailing) {
                if hasUnreadTail || !nearBottom {
                    Button("Latest messages", systemImage: "arrow.down") {
                        proxy.scrollTo("nearby-tail", anchor: .bottom)
                        nearBottom = true
                        hasUnreadTail = false
                    }
                    .labelStyle(.iconOnly).buttonStyle(.bordered).buttonBorderShape(.circle).padding()
                }
            }
        }
    }

    private func publicMessage(_ message: PublicMeshModel.Message, proxy: ScrollViewProxy) -> some View {
        HStack {
            if message.own { Spacer(minLength: 40) }
            VStack(alignment: .leading, spacing: 3) {
                if !message.own {
                    Text(verbatim: message.author).font(.caption.weight(.semibold)).foregroundStyle(accent)
                        .lineLimit(1)
                }
                QuotedMessageBody(bodyText: message.body, jump: message.replyID.map { target in
                    { proxy.scrollTo(target, anchor: .center) }
                })
                Text(message.time, format: .dateTime.hour().minute())
                    .font(.caption2)
                    #if os(iOS)
                    .foregroundStyle(message.own ? palette.ink : Color.secondary)
                    #else
                    .foregroundStyle(.secondary)
                    #endif
            }
            #if os(iOS)
            .modifier(MessageSurface(outgoing: message.own))
            #else
            .padding(.horizontal, 12).padding(.vertical, 8)
            .background(message.own ? accent.opacity(0.14) : Color.secondary.opacity(0.10),
                        in: RoundedRectangle(cornerRadius: 16))
            #endif
            .modifier(TextMessageMenu(text: message.body, canReply: !model.isSending, canReact: model.running && !model.isSending,
                reply: { quote in
                    replyID = message.id
                    reply = quote
                    #if os(iOS)
                    emoji = false; composerFocused = true
                    #endif
                },
                react: { quote, emoji in
                    let value = message.reactions["local"] == emoji ? "↩" : emoji
                    model.send(QuotedText.compose(value, replyingTo: "\(quote) 〔↪1m:\(message.id)〕"))
                },
                forward: { messageAction = .forward(message.body) },
                delete: { deletion = message },
                select: { messageAction = .select(message.body) }))
            .modifier(BubbleReactions(values: Array(message.reactions.values), outgoing: message.own))
            .frame(maxWidth: 520, alignment: message.own ? .trailing : .leading)
            if !message.own { Spacer(minLength: 40) }
        }
    }
}
