import SwiftUI
import QuickLook
import ImageIO
import WozaiCore

struct HistorySearch: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    var peerID: String?
    @State var query = ""
    @State private var results: [HistoryMatch] = []
    @State private var files: [AttachmentRecord] = []
    @State private var more = false
    @State private var loading = false
    @State private var preview: URL?
    @State private var failure: String?
    @State private var cursor: Int64 = .max
    private var term: String { query.trimmingCharacters(in: .whitespacesAndNewlines) }
    private var contacts: [Conversation] {
        guard peerID == nil, !term.isEmpty else { return [] }
        return model.conversations.filter { $0.nickname.localizedCaseInsensitiveContains(term) }
    }

    var body: some View {
        NavigationStack {
            List {
                if let failure { Text(failure).foregroundStyle(.secondary) }
                if !contacts.isEmpty {
                    Section("Chats") {
                        ForEach(contacts) { contact in
                            Button { open(contact.id) } label: { Text(verbatim: contact.nickname) }
                        }
                    }
                }
                if !files.isEmpty {
                    Section("Files") {
                        ForEach(files, id: \.key) { item in
                            Button {
                                let url = item.outgoing ? item.path : item.destination
                                model.accessFile(url)
                                if FileManager.default.fileExists(atPath: url.path) { preview = url }
                                else { failure = CocoaError(.fileNoSuchFile).localizedDescription }
                            } label: {
                                Label { result(item.info.name, peer: item.peerID) } icon: { Image(systemName: "doc") }
                            }
                        }
                    }
                }
                if !results.isEmpty {
                    Section("Messages") {
                        ForEach(results) { match in
                            Button { open(match.peerID, hit: match) } label: {
                                result(match.snippet, peer: match.peerID)
                            }
                        }
                        if more && !loading {
                            Button("Earlier messages") { cursor = results.last?.id ?? .max }
                        }
                    }
                }
                if loading { ProgressView() }
            }
            .overlay {
                if !term.isEmpty && results.isEmpty && contacts.isEmpty && files.isEmpty && !loading && failure == nil {
                    ContentUnavailableView.search(text: term)
                }
            }
            .navigationTitle("Search messages and files")
            .searchable(text: $query, prompt: "Search messages and files")
            .toolbar { ToolbarItem(placement: .cancellationAction) { Button("Done") { dismiss() } } }
            .onChange(of: term) { _, _ in cursor = .max }
            .task(id: "\(cursor):\(term)") { await search(term, before: cursor) }
            .quickLookPreview($preview)
        }
        #if os(macOS)
        .frame(minWidth: 480, minHeight: 400)
        #endif
    }

    private func result(_ body: String, peer: String) -> some View {
        VStack(alignment: .leading, spacing: 4) {
            if peerID == nil {
                Text(verbatim: model.conversations.first { $0.id == peer }?.nickname ?? peer)
                    .font(.caption).foregroundStyle(.secondary)
            }
            Text(verbatim: body).lineLimit(3).multilineTextAlignment(.leading)
        }
    }

    private func open(_ id: String, hit: HistoryMatch? = nil) {
        model.selectedHit = hit
        dismiss()
        if peerID == nil { model.openConversation(id) }
    }

    @MainActor private func search(_ value: String, before: Int64) async {
        failure = nil
        if before == .max { files = []; results = []; more = false }
        loading = !value.isEmpty
        guard !value.isEmpty else { return }
        defer { if !Task.isCancelled { loading = false } }
        do {
            try await Task.sleep(for: .milliseconds(220))
            let page = try await model.searchMessages(value, peerID: peerID, before: before)
            try Task.checkCancellation()
            results.append(contentsOf: page)
            more = page.count == 50
            if before == .max {
                let all = try await model.fileHistory(peerID: peerID)
                try Task.checkCancellation()
                files = all.reversed().filter {
                    ($0.outgoing || $0.state == "received") && $0.info.name.localizedCaseInsensitiveContains(value)
                }
            }
        } catch { if !Task.isCancelled { failure = error.localizedDescription } }
    }
}

struct BatchFileMenu: View {
    @Environment(AppModel.self) private var model
    let contact: Conversation
    @Binding var confirming: Bool
    var body: some View {
        let records = model.batchFiles(contact)
        let paused = records.filter { $0.state == "paused" || $0.state == "publishing" }
        let running = records.filter { ["queued", "sending", "receiving"].contains($0.state) }
        let failed = records.filter { $0.state == "failed" && $0.outgoing }
        if !records.isEmpty {
            Menu("Transfers", systemImage: "arrow.up.arrow.down") {
                if !running.isEmpty {
                    Button("Pause all", systemImage: "pause") { model.controlFiles(running) }
                }
                if !paused.isEmpty {
                    Button("Resume all", systemImage: "play") { model.controlFiles(paused, resume: true) }
                }
                if !failed.isEmpty {
                    Button("Retry failed transfers", systemImage: "arrow.clockwise") { model.retryFiles(failed) }
                }
                if records.count > failed.count {
                    Button("Cancel all transfers", systemImage: "xmark", role: .destructive) { confirming = true }
                }
            }
        }
    }
}

extension AppModel {
    func batchFiles(_ contact: Conversation) -> [AttachmentRecord] {
        transfers.values.filter {
            $0.peerID == contact.id && $0.root == contact.root &&
            !["received", "saved", "canceled"].contains($0.state) && ($0.outgoing || $0.state != "failed")
        }.sorted { $0.order < $1.order }
    }
}

struct TrustedDevices: View {
    @Environment(AppModel.self) private var model
    @State private var forgetting: Conversation?
    var body: some View {
        let trusted = model.conversations.filter(\.remembered)
        if !trusted.isEmpty {
            Section("Trusted devices") {
                ForEach(trusted) { contact in
                    HStack {
                        ContactPicture(contact: contact, size: 36, connected: model.connected(contact.id))
                        VStack(alignment: .leading) {
                            Text(verbatim: contact.nickname)
                            Text(verbatim: contact.id).font(.caption.monospaced()).foregroundStyle(.secondary)
                                .textSelection(.enabled)
                            if contact.verified { Label("Verified", systemImage: "checkmark.shield").font(.caption) }
                        }
                        Spacer()
                        Menu {
                            Button("Forget device", systemImage: "person.crop.circle.badge.minus", role: .destructive) {
                                forgetting = contact
                            }
                        } label: { Image(systemName: "ellipsis.circle") }.accessibilityLabel("Conversation actions")
                    }
                }
            }
            .confirmationDialog("Forget device", isPresented: Binding(get: { forgetting != nil },
                set: { if !$0 { forgetting = nil } }), presenting: forgetting) { device in
                Button("Forget device", role: .destructive) { Task { await model.forget(device) } }
                Button("Cancel", role: .cancel) {}
            } message: { device in Text(verbatim: device.nickname) }
        }
    }
}

struct ContactPicture: View {
    @Environment(AppModel.self) private var model
    @Environment(\.palette) private var palette
    let contact: Conversation
    let size: CGFloat
    let connected: Bool
    @State private var photo: CGImage?
    @State private var owner: Data?

    var body: some View {
        Group {
            if let photo, owner == contact.root {
                Image(decorative: photo, scale: 1).resizable().scaledToFill()
                    .frame(width: size, height: size).clipShape(Circle())
                    .overlay(alignment: .bottomTrailing) {
                        if connected {
                            Circle().fill(.green).frame(width: size * 0.3, height: size * 0.3)
                                .overlay { Circle().strokeBorder(palette.paper, lineWidth: 2) }
                        }
                    }
            } else {
                ContactMonogram(name: contact.nickname, size: size, connected: connected)
            }
        }
        .task(id: contact.root.base64EncodedString() + String(model.revision[contact.id, default: 0])) {
            let bytes = await model.picture(contact)
            guard !Task.isCancelled else { return }
            owner = contact.root
            photo = bytes.flatMap { CGImageSourceCreateWithData($0 as CFData, nil) }
                .flatMap { CGImageSourceCreateImageAtIndex($0, 0, nil) }
        }
    }
}
