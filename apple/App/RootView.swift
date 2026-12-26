import SwiftUI
import WozaiCore
#if os(iOS)
import UIKit
#endif

private struct FindNearbyEnvironmentKey: EnvironmentKey {
    static let defaultValue: @MainActor () -> Void = {}
}

extension EnvironmentValues {
    var findNearby: @MainActor () -> Void {
        get { self[FindNearbyEnvironmentKey.self] }
        set { self[FindNearbyEnvironmentKey.self] = newValue }
    }
}

#if os(macOS)
private struct FindNearbyFocusedKey: FocusedValueKey {
    typealias Value = @MainActor () -> Void
}

extension FocusedValues {
    var findNearby: (@MainActor () -> Void)? {
        get { self[FindNearbyFocusedKey.self] }
        set { self[FindNearbyFocusedKey.self] = newValue }
    }
}
#endif

@MainActor
struct RootView: View {
    @Environment(AppModel.self) private var model
    @Environment(PublicMeshModel.self) private var mesh
    @Environment(\.scenePhase) private var scenePhase
    #if os(macOS)
    @State private var consentPresented = false
    @State private var presentedFileToken: UUID?
    #endif

    var body: some View {
        @Bindable var model = model
        Group {
            if model.initialized {
                #if os(macOS)
                MacNavigation()
                #else
                MobileNavigation()
                #endif
            } else if let error = model.startupError {
                ContentUnavailableView {
                    Label("Couldn’t open NearbyIM", systemImage: "exclamationmark.triangle")
                } description: { Text(verbatim: error) } actions: {
                    Button("Try again") { Task { await model.bootstrap() } }
                }
            } else { ProgressView("Opening NearbyIM…") }
        }
        .task { await model.bootstrap(); model.loadShare() }
        .onChange(of: scenePhase) { _, phase in
            if phase == .active { model.loadShare() }
        }
        .sheet(item: Binding(get: { model.shareRecipient == nil ? model.sharedItem : nil }, set: { _ in })) { item in
            SharedItemPicker(item: item).interactiveDismissDisabled()
        }
        .onChange(of: model.nickname, initial: true) { _, name in mesh.nickname = name }
        #if os(macOS)
        .sheet(item: $model.consent, onDismiss: { consentPresented = false; model.dismissConsent() }) { peer in
            ConsentView(peer: peer)
                .environment(model)
                .presentationDetents([.medium, .large])
                .onAppear { consentPresented = true }
        }
        .sheet(item: Binding(get: { consentPresented ? nil : model.fileOfferPresentation }, set: { _ in
            // Reject an interactive dismissal after the native transition, never before a button action.
        }), onDismiss: {
            if let expected = presentedFileToken { model.decideFile(false, expected: expected) }
        }) { prompt in
            VStack(alignment: .leading, spacing: 20) {
                Label("Receive file?", systemImage: "doc.badge.arrow.down").font(.title2)
                Text(verbatim: model.fileSender(prompt.id)).font(.subheadline)
                Text(verbatim: prompt.info.name).textSelection(.enabled)
                Text(ByteCountFormatter.string(fromByteCount: Int64(prompt.info.size), countStyle: .file)).foregroundStyle(.secondary)
                HStack {
                    Button("Reject", role: .cancel) { model.decideFile(false, expected: prompt.id) }
                    Spacer()
                    Button("Receive") { model.decideFile(true, expected: prompt.id) }.buttonStyle(.borderedProminent)
                }
            }
            .padding(24)
            .presentationDetents([.medium])
            .onAppear { presentedFileToken = prompt.id }
            .frame(minWidth: 360, minHeight: 220)
        }
        #endif
        .alert("NearbyIM", isPresented: Binding(get: { model.notice != nil }, set: { if !$0 { model.notice = nil } })) {
            Button("OK", role: .cancel) { model.notice = nil }
        } message: { Text(verbatim: model.notice?.message ?? "") }
        .onChange(of: scenePhase, initial: true) { _, phase in
            #if os(iOS)
            if phase == .background { mesh.suspend();Task { await model.suspend() } }
            if phase == .active { mesh.resume();model.resume() }
            #else
            model.windowActive = phase == .active
            mesh.windowActive = phase == .active
            #endif
        }
    }
}

#if os(iOS)
extension View {
    func mobileRootTitle(_ title: LocalizedStringKey) -> some View {
        navigationTitle(title).toolbarTitleDisplayMode(.inlineLarge)
    }
}

private enum AppTab: String, Hashable { case chats, nearby, settings }

@MainActor
private struct MobileNavigation: View {
    @Environment(AppModel.self) private var model
    @Environment(PublicMeshModel.self) private var mesh
    @SceneStorage("selectedTab") private var tab = AppTab.chats
    @State private var privateDevices = false

    var body: some View {
        Group {
            if #available(iOS 18, *) {
                TabView(selection: $tab) {
                    Tab("Chats", systemImage: "bubble.left.and.bubble.right", value: .chats) { chats }
                    Tab("Nearby", systemImage: "antenna.radiowaves.left.and.right", value: .nearby) { nearby }
                    Tab("Settings", systemImage: "gearshape", value: .settings) { NavigationStack { SettingsView() } }
                }
                .tabViewStyle(.tabBarOnly)
            } else {
                TabView(selection: $tab) {
                    chats.tabItem { Label("Chats", systemImage: "bubble.left.and.bubble.right") }.tag(AppTab.chats)
                    nearby.tabItem { Label("Nearby", systemImage: "antenna.radiowaves.left.and.right") }.tag(AppTab.nearby)
                    NavigationStack { SettingsView() }.tabItem { Label("Settings", systemImage: "gearshape") }.tag(AppTab.settings)
                }
            }
        }
        .onChange(of: mesh.openFromNotification, initial: true) { _, request in
            if request != nil {
                privateDevices = false
                tab = .nearby
                mesh.openFromNotification = nil
            }
        }
        .onChange(of: model.openedConversation, initial: true) { _, opened in
            if opened != nil { privateDevices = false; tab = .chats }
        }
        .onChange(of: tab) { _, newTab in if newTab != .chats { model.clearViewedConversation() } }
        .environment(\.findNearby, findDevices)
    }

    private var chats: some View {
        ChatsView(findNearby: findDevices)
    }

    private var nearby: some View {
        NavigationStack {
            PublicMeshView(onPrivate: { privateDevices = true })
                .navigationDestination(isPresented: $privateDevices) { NearbyView() }
        }
    }

    private func findDevices() {
        tab = .nearby
        privateDevices = true
    }
}

private enum ChatActivityGroup: CaseIterable {
    case today, yesterday, earlier

    var title: LocalizedStringKey {
        switch self {
        case .today: "Today"
        case .yesterday: "Yesterday"
        case .earlier: "Earlier"
        }
    }

    func contains(_ milliseconds: UInt64) -> Bool {
        let date = Date(timeIntervalSince1970: Double(milliseconds) / 1000)
        let calendar = Calendar.current
        if calendar.isDateInToday(date) { return self == .today }
        if calendar.isDateInYesterday(date) { return self == .yesterday }
        return self == .earlier
    }
}

@MainActor
private struct ChatsView: View {
    @Environment(AppModel.self) private var model
    @Environment(\.horizontalSizeClass) private var sizeClass
    @Environment(\.palette) private var palette
    @SceneStorage("selectedConversation") private var selection = ""
    @SceneStorage("lastConversationOpening") private var lastOpening = ""
    @State private var visibility = NavigationSplitViewVisibility.all
    @State private var path: [String] = []
    @State private var pendingOpening: AppModel.ConversationOpening?
    @State private var search = ""
    @State private var history = false
    let findNearby: () -> Void

    private var usesTabletLayout: Bool {
        UIDevice.current.userInterfaceIdiom == .pad && sizeClass == .regular
    }

    private var filteredConversations: [Conversation] {
        let query = search.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !query.isEmpty else { return model.conversations }
        return model.conversations.filter {
            $0.nickname.localizedCaseInsensitiveContains(query) || ($0.preview?.localizedCaseInsensitiveContains(query) ?? false)
        }
    }

    var body: some View {
        Group {
            if usesTabletLayout {
                tabletChats
            } else {
                NavigationStack(path: $path) {
                    conversationList
                        .toolbar(.visible, for: .tabBar)
                        .navigationDestination(for: String.self) { id in
                            if let contact = model.conversations.first(where: { $0.id == id }) {
                                ChatDetailView(contact: contact).id(id)
                                    .toolbar(.hidden, for: .tabBar)
                            }
                        }
                }
            }
        }
        .onChange(of: usesTabletLayout) { _, tablet in
            if tablet {
                selection = path.last ?? ""
                visibility = .all
                path = []
            } else {
                path = selection.isEmpty ? [] : [selection]
            }
        }
        .onChange(of: model.openedConversation, initial: true) { _, opened in
            pendingOpening = opened
            revealConnectedConversation()
        }
        .onChange(of: model.conversations.map(\.id)) { _, _ in revealConnectedConversation() }
    }

    private var tabletChats: some View {
        GeometryReader { geometry in
            NavigationSplitView(columnVisibility: $visibility) {
                conversationList
                    .modifier(AdjustableSidebar(key: "chatColumnFraction", total: geometry.size.width, initial: 328,
                                                minimum: 244, allowsResize: true))
            } detail: {
                if let contact = model.conversations.first(where: { $0.id == selection }) {
                    ChatDetailView(contact: contact, showsTabletHeader: true).id(contact.id)
                } else {
                    ContentUnavailableView("Choose a conversation", systemImage: "bubble.left.and.bubble.right")
                        .modifier(PrivateRequestInset())
                }
            }
            .navigationSplitViewStyle(.balanced)
        }
        .toolbar(.visible, for: .tabBar)
    }

    private var conversationList: some View {
        let conversations = filteredConversations
        return List {
            if !search.isEmpty {
                Button("Search messages and files", systemImage: "text.magnifyingglass") { history = true }
            }
            ForEach(ChatActivityGroup.allCases, id: \.self) { group in
                let contacts = conversations.filter { group.contains($0.lastActivity) }
                if !contacts.isEmpty {
                    Section(group.title) {
                        ForEach(contacts) { contact in
                            let selected = usesTabletLayout && selection == contact.id
                            let connected = model.connected(contact.id)
                            Button { openConversation(contact.id) } label: {
                                ConversationLabel(contact: contact, connected: connected, selected: selected)
                            }
                            .buttonStyle(.plain)
                            .listRowInsets(EdgeInsets(top: 0, leading: 8, bottom: 0, trailing: 8))
                            .listRowBackground(Color.clear)
                            .listRowSeparator(.hidden)
                            .accessibilityAddTraits(selected ? .isSelected : [])
                            .accessibilityValue(connected ? Text("Connected") : Text(verbatim: ""))
                            .accessibilityIdentifier("conversation-" + contact.id)
                        }
                    }
                }
            }
        }
        .listStyle(.plain)
        .scrollContentBackground(.hidden)
        .background(palette.paper)
        .overlay {
            if model.conversations.isEmpty {
                ContentUnavailableView {
                    Label("No chats yet", systemImage: "bubble.left.and.bubble.right")
                } description: {
                    Text("Find a nearby device to start a conversation.")
                } actions: {
                    Button("Find nearby devices", systemImage: "antenna.radiowaves.left.and.right", action: findNearby)
                        .buttonStyle(.borderedProminent)
                }
            } else if conversations.isEmpty && search.isEmpty {
                ContentUnavailableView.search(text: search)
            }
        }
        .modifier(PrivateRequestInset(enabled: !usesTabletLayout))
        .mobileRootTitle("NearbyIM")
        .sheet(isPresented: $history) { HistorySearch(query: search) }
        .searchable(text: $search, placement: .navigationBarDrawer(displayMode: usesTabletLayout ? .always : .automatic),
                    prompt: "Search conversations")
        .toolbar {
            ToolbarItemGroup(placement: .topBarTrailing) {
                ChatConnectionIndicator(action: findNearby)
                Button("New chat", systemImage: "square.and.pencil", action: findNearby)
                    .labelStyle(.iconOnly)
                    .accessibilityIdentifier("newChat")
            }
        }
    }

    private func openConversation(_ id: String) {
        if usesTabletLayout {
            selection = id
        } else {
            path = [id]
        }
    }

    private func revealConnectedConversation() {
        guard let opening = pendingOpening, opening.generation.uuidString != lastOpening,
              model.conversations.contains(where: { $0.id == opening.peerID }) else { return }
        // READY can arrive before the asynchronous conversation reload.
        openConversation(opening.peerID)
        lastOpening = opening.generation.uuidString
        pendingOpening = nil
    }
}

@MainActor
struct ChatConnectionIndicator: View {
    @Environment(AppModel.self) private var model
    @Environment(PublicMeshModel.self) private var mesh
    @Environment(\.wozaiAccent) private var accent
    @Environment(\.palette) private var palette
    let action: () -> Void

    var body: some View {
        Button(action: action) {
            Group {
                if model.connectionState == .connecting {
                    ProgressView().controlSize(.small)
                } else {
                    Image(systemName: symbol)
                        .font(.system(size: 19, weight: .medium))
                        .foregroundStyle(model.connectionState == .connected ? accent : Color.secondary)
                }
            }
            .frame(width: 32, height: 32)
            .overlay(alignment: .topTrailing) {
                if mesh.running {
                    Text(mesh.neighbors.count, format: .number)
                        .font(.caption2.weight(.semibold).monospacedDigit())
                        .foregroundStyle(palette.ink)
                        .padding(.horizontal, 5)
                        .frame(minWidth: 18, minHeight: 18)
                        .background(palette.fill, in: Capsule())
                        .offset(x: 4, y: -2)
                }
            }
        }
        .accessibilityLabel("Connection status")
        .accessibilityValue(Text(verbatim: status))
        .accessibilityIdentifier("chatConnectionStatus")
    }

    private var symbol: String {
        switch model.connectionState {
        case .connected:
            switch model.connectionPath.kind {
            case .wifi: return "wifi"
            case .bluetoothLE: return "antenna.radiowaves.left.and.right"
            default: return "network"
            }
        case .awaitingConsent: return "person.crop.circle.badge.questionmark"
        default: return "dot.radiowaves.left.and.right"
        }
    }

    private var status: String {
        let connection: String
        switch model.connectionState {
        case .idle: connection = String(appLocalized: "Not connected")
        case .connecting: connection = String(appLocalized: "Connecting…")
        case .awaitingConsent: connection = String(appLocalized: "Private chat request")
        case .connected:
            let transport = model.connectionPath.kind == .bluetoothLE
                ? String(appLocalized: "Bluetooth LE") : String(appLocalized: "Local network")
            connection = "\(transport) · \(String(appLocalized: "Connected"))"
        }
        let reception: String
        if mesh.running {
            reception = String(appLocalized: "Direct connections: \(mesh.neighbors.count)")
        } else if mesh.starting {
            reception = String(appLocalized: "Starting reception…")
        } else {
            reception = mesh.status
        }
        return "\(connection) · \(reception)"
    }
}
#endif

#if os(macOS)
@MainActor
private struct MacNavigation: View {
    @Environment(AppModel.self) private var model
    @State private var history = false
    @SceneStorage("sidebarSelection") private var selection = "nearby"

    var body: some View {
        GeometryReader { geometry in
            NavigationSplitView {
                List(selection: Binding<String?>(get: { selection.isEmpty ? nil : selection }, set: { selection = $0 ?? "" })) {
                    Label("Private devices", systemImage: "person.2").tag("nearby").accessibilityIdentifier("nearbyDestination")
                    Label("Nearby", systemImage: "antenna.radiowaves.left.and.right").tag("mesh")
                    Section("Chats") {
                        ForEach(model.conversations) { contact in
                            ConversationLabel(contact: contact, connected: model.connected(contact.id))
                                .tag("chat:" + contact.id)
                                .accessibilityIdentifier("conversation-" + contact.id)
                        }
                    }
                }
                .listStyle(.sidebar)
                .navigationTitle("NearbyIM")
                .modifier(AdjustableSidebar(key: "macColumnFraction", total: geometry.size.width, initial: 240, minimum: 180))
            } detail: {
                if let contact = model.conversations.first(where: { "chat:" + $0.id == selection }) {
                    ChatDetailView(contact: contact).id(contact.id)
                } else if selection == "mesh" { PublicMeshView() }
                else { NearbyView() }
            }
            .navigationSplitViewStyle(.balanced)
        }
        .frame(minWidth: 600, minHeight: 420)
        .sheet(isPresented: $history) { HistorySearch() }
        .toolbar {
            ToolbarItem {
                Button("Search messages and files", systemImage: "magnifyingglass") { history = true }
                    .keyboardShortcut("f", modifiers: [.command, .shift])
            }
            ToolbarItem { Button("New chat", systemImage: "square.and.pencil") { selection = "nearby" }.help("Find nearby devices") }
        }
        .onChange(of: mesh.openFromNotification, initial: true) { _, request in
            if request != nil { selection = "mesh"; mesh.openFromNotification = nil }
        }
        .onChange(of: model.openedConversation) { _, opening in
            if let opening { selection = "chat:" + opening.peerID }
        }
        .environment(\.findNearby, { selection = "nearby" })
        // Discovery commands follow the key scene instead of broadcasting through the shared model.
        .focusedSceneValue(\.findNearby, { selection = "nearby" })
    }
}
#endif

@MainActor
struct ConversationLabel: View {
    @Environment(\.wozaiAccent) private var accent
    @Environment(\.dynamicTypeSize) private var typeSize
    let contact: Conversation
    var connected = false
    #if os(iOS)
    var selected = false
    @Environment(\.palette) private var palette
    @ScaledMetric(relativeTo: .body) private var avatarSize: CGFloat = 48
    #endif

    var body: some View {
        #if os(iOS)
        HStack(spacing: 12) {
            ContactPicture(contact: contact, size: avatarSize, connected: connected)
            VStack(alignment: .leading, spacing: 4) {
                if typeSize.isAccessibilitySize {
                    name
                    date
                } else {
                    HStack(alignment: .firstTextBaseline, spacing: 8) {
                        name
                        Spacer(minLength: 0)
                        date
                    }
                }
                preview
                    .font(.subheadline).foregroundStyle(.secondary)
                    .lineLimit(typeSize.isAccessibilitySize ? 3 : 2)
            }
            .frame(maxWidth: .infinity, alignment: .leading)
        }
        .padding(.horizontal, 12).padding(.vertical, 10)
        .background(selected ? palette.fill.opacity(0.17) : Color.clear,
                    in: RoundedRectangle(cornerRadius: 18, style: .continuous))
        .overlay(alignment: .leading) {
            if selected { Capsule().fill(accent).frame(width: 3, height: 28) }
        }
        .overlay(alignment: .bottom) {
            if !selected {
                Divider().padding(.leading, avatarSize + 24).padding(.trailing, 12)
            }
        }
        .contentShape(Rectangle())
        .accessibilityElement(children: .combine)
        #else
        ViewThatFits(in: .horizontal) {
            if !typeSize.isAccessibilitySize {
                HStack(alignment: .top, spacing: 12) {
                    avatar
                    summary.frame(maxWidth: .infinity, alignment: .leading)
                    date
                }
            }
            HStack(alignment: .top, spacing: 12) {
                avatar
                VStack(alignment: .leading, spacing: 4) {
                    summary
                    date
                }
            }
        }
        .padding(.vertical, 5)
        .accessibilityElement(children: .combine)
        #endif
    }

    private var name: some View {
        Text(verbatim: contact.nickname).font(.headline)
            .lineLimit(typeSize.isAccessibilitySize ? 2 : 1)
            .layoutPriority(1)
    }

    @ViewBuilder private var preview: some View {
        if let text = contact.preview, !text.isEmpty { Text(verbatim: text) }
        else { Text("No messages yet") }
    }

    #if os(macOS)
    private var avatar: some View {
        ContactPicture(contact: contact, size: 36, connected: connected)
    }
    private var summary: some View {
        VStack(alignment: .leading, spacing: 4) {
            name
            preview.font(.subheadline).foregroundStyle(.secondary).lineLimit(1)
            if connected {
                Label("Connected", systemImage: "circle.fill").font(.caption).foregroundStyle(.secondary)
            }
        }
    }
    #endif
    @ViewBuilder private var date: some View {
        if contact.lastActivity > 0 {
            let value = Date(timeIntervalSince1970: Double(contact.lastActivity) / 1000)
            let calendar = Calendar.current
            let format: Date.FormatStyle = calendar.isDateInToday(value) ? .dateTime.hour().minute()
                : calendar.isDate(value, equalTo: .now, toGranularity: .year) ? .dateTime.month(.abbreviated).day()
                : .dateTime.year(.defaultDigits).month(.twoDigits).day(.twoDigits)
            Text(value, format: format)
                .font(.caption).foregroundStyle(.secondary)
                .fixedSize(horizontal: true, vertical: false)
                .accessibilityLabel(Text(value, format: .dateTime.year().month(.wide).day().hour().minute()))
                .accessibilityIdentifier("conversationDate")
        }
    }
}

#if os(iOS)
@MainActor
struct PrivateRequestInset: ViewModifier {
    @Environment(AppModel.self) private var model
    var enabled = true

    func body(content: Content) -> some View {
        content.safeAreaInset(edge: .top, spacing: 0) {
            if enabled, let peer = model.consent {
                PrivateRequestBanner(peer: peer, generation: model.verificationGeneration)
            } else if enabled, let file = model.fileOfferPresentation {
                FileRequestBanner(prompt: file)
            }
        }
    }
}

@MainActor
private struct PrivateRequestBanner: View {
    @Environment(AppModel.self) private var model
    let peer: VerifiedPeer
    let generation: UUID

    var body: some View {
        VStack(alignment: .leading, spacing: 5) {
            Label("Private chat request", systemImage: "person.crop.circle.badge.questionmark")
                .font(.subheadline.weight(.semibold))
                .accessibilityIdentifier("privateRequest")
            Text(verbatim: peer.nickname).font(.headline).lineLimit(1)
            Text("Accept this connection only if you recognize the device. A name is not proof of identity.")
                .font(.caption).foregroundStyle(.secondary)
            ViewThatFits(in: .horizontal) {
                HStack(spacing: 10) { actions }
                VStack(alignment: .leading, spacing: 4) { actions }
            }
        }
        .padding(.horizontal, 16).padding(.vertical, 8)
        .frame(maxWidth: 700, alignment: .leading)
        .frame(maxWidth: .infinity)
        .background(.regularMaterial)
    }

    @ViewBuilder private var actions: some View {
        Button(role: .cancel) { model.declineConsent(generation: generation) } label: {
            Text("Decline").frame(minHeight: 44).contentShape(Rectangle())
        }
        Button { model.approve(remember: false, generation: generation) } label: {
            Text("Accept once").frame(minHeight: 44).contentShape(Rectangle())
        }.accessibilityIdentifier("consentOnce")
        Button { model.approve(remember: true, generation: generation) } label: {
            Text("Accept and remember").frame(minHeight: 32)
        }.buttonStyle(.borderedProminent)
    }
}

@MainActor
private struct FileRequestBanner: View {
    @Environment(AppModel.self) private var model
    let prompt: AttachmentConsent.Prompt

    var body: some View {
        VStack(alignment: .leading, spacing: 5) {
            Label("Receive file?", systemImage: "doc.badge.arrow.down").font(.subheadline.weight(.semibold))
            Text(verbatim: model.fileSender(prompt.id)).font(.caption)
            Text(verbatim: prompt.info.name).font(.headline).lineLimit(2)
            Text(ByteCountFormatter.string(fromByteCount: Int64(prompt.info.size), countStyle: .file))
                .font(.caption).foregroundStyle(.secondary)
            HStack(spacing: 12) {
                Button(role: .cancel) { model.decideFile(false, expected: prompt.id) } label: {
                    Text("Reject").frame(minHeight: 44).contentShape(Rectangle())
                }
                Button { model.decideFile(true, expected: prompt.id) } label: {
                    Text("Receive").frame(minHeight: 32)
                }.buttonStyle(.borderedProminent)
            }
        }
        .padding(.horizontal, 16).padding(.vertical, 8)
        .frame(maxWidth: 700, alignment: .leading)
        .frame(maxWidth: .infinity)
        .background(.regularMaterial)
    }
}
#endif

@MainActor
private struct ConsentView: View {
    @Environment(AppModel.self) private var model
    let peer: VerifiedPeer
    var body: some View {
        NavigationStack {
            Form {
                Section {
                    LabeledContent("Device") { Text(verbatim: peer.nickname) }
                    Text("Accept this connection only if you recognize the device. A name is not proof of identity.")
                    Text(verbatim: peer.fingerprint).font(.caption.monospaced()).textSelection(.enabled)
                }
                Section {
                    Button("Accept and remember") { model.approve(remember: true) }
                    Button("Accept once") { model.approve(remember: false) }.accessibilityIdentifier("consentOnce")
                    Button("Decline", role: .cancel) { model.disconnect() }
                } footer: { Text("Remembering a device is separate from comparing its safety code.") }
            }
            .formStyle(.grouped)
            .navigationTitle("Allow this device?")
        }
        #if os(macOS)
        .frame(minWidth: 440, idealWidth: 480, minHeight: 420)
        #endif
    }
}
