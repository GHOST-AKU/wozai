import SwiftUI
import WozaiCore
import UniformTypeIdentifiers
#if os(macOS)
import AppKit
#else
import UIKit
#endif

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

struct QuotedMessageBody: View {
    let bodyText: String
    var jump: (() -> Void)? = nil
    @State private var expanded = false
    @State private var fullHeight: CGFloat = 0
    @State private var limitedHeight: CGFloat = 0

    var body: some View {
        let message = QuotedText.split(bodyText)
        VStack(alignment: .leading, spacing: 4) {
            if let quote = message?.quote {
                let preview = Text(verbatim: quote).font(.caption).lineLimit(2)
                    .padding(.horizontal, 8).padding(.vertical, 4)
                    .background(.primary.opacity(0.08), in: RoundedRectangle(cornerRadius: 6))
                if let jump { Button(action: jump) { preview }.buttonStyle(.plain) }
                else { preview }
            }
            let text = Text(verbatim: message?.body ?? bodyText)
            text.lineLimit(expanded ? nil : 10)
                .background {
                    ZStack {
                        text.fixedSize(horizontal: false, vertical: true)
                            .onGeometryChange(for: CGFloat.self) { $0.size.height } action: { fullHeight = $0 }
                        text.lineLimit(10).fixedSize(horizontal: false, vertical: true)
                            .onGeometryChange(for: CGFloat.self) { $0.size.height } action: { limitedHeight = $0 }
                    }.hidden().accessibilityHidden(true)
                }
            if limitedHeight > 0 && fullHeight > limitedHeight + 0.5 {
                Button { expanded.toggle() } label: {
                    Label(LocalizedStringKey(expanded ? "Collapse" : "Expand"), systemImage: expanded ? "chevron.up" : "chevron.down")
                }.font(.caption).buttonStyle(.borderless)
            }
        }
    }
}

struct BubbleReactions: ViewModifier {
    let values: [String]
    let outgoing: Bool
    @Environment(\.accessibilityReduceMotion) private var reduce
    @GestureState private var pressed = false

    func body(content: Content) -> some View {
        let badges = values.filter { !$0.isEmpty }
        let groups = Dictionary(grouping: badges, by: { $0 })
        content
            .scaleEffect(pressed && !reduce ? 0.965 : 1)
            .animation(reduce ? nil : .spring(response: 0.22, dampingFraction: 0.72), value: pressed)
            .simultaneousGesture(LongPressGesture(minimumDuration: 0.45).updating($pressed) { value, state, _ in state = value })
            .overlay(alignment: outgoing ? .bottomLeading : .bottomTrailing) {
                if !badges.isEmpty {
                    HStack(spacing: 4) {
                        ForEach(groups.keys.sorted(), id: \.self) { emoji in
                            Text(verbatim: emoji)
                            if let count = groups[emoji]?.count, count > 1 { Text(verbatim: String(count)).font(.caption2) }
                        }
                    }.font(.callout).padding(.horizontal, 7).padding(.vertical, 3)
                        .background(.regularMaterial, in: Capsule())
                        .shadow(color: .black.opacity(0.13), radius: 3, y: 2)
                        .offset(y: 15).id(badges)
                        .transition(reduce ? .opacity : .scale(scale: 0.25).combined(with: .opacity))
                }
            }
            .padding(.bottom, badges.isEmpty ? 0 : 15)
            .animation(reduce ? nil : .spring(response: 0.36, dampingFraction: 0.6), value: badges)
    }
}

struct MessageReplyPreview: View {
    let quote: String
    let cancel: () -> Void

    var body: some View {
        HStack(spacing: 10) {
            Image(systemName: "arrowshape.turn.up.left").accessibilityHidden(true)
            Text(verbatim: quote).lineLimit(2)
            Spacer(minLength: 0)
            Button("Cancel reply", systemImage: "xmark.circle.fill", action: cancel)
                .labelStyle(.iconOnly).frame(minWidth: 44, minHeight: 44)
                .buttonStyle(.borderless)
        }
        .font(.subheadline)
        .padding(.leading, 12)
        .background(.secondary.opacity(0.1), in: RoundedRectangle(cornerRadius: 12))
    }
}

@MainActor
struct TextMessageMenu: ViewModifier {
    let text: String
    let canReply: Bool
    let canReact: Bool
    let reply: (String) -> Void
    let react: (String, String) -> Void
    let forward: () -> Void
    let delete: () -> Void
    let select: () -> Void

    func body(content: Content) -> some View {
        let quote = QuotedText.preview(text)
        #if os(iOS)
        let bubble = content.contentShape(.contextMenuPreview, RoundedRectangle(cornerRadius: 16))
        #else
        let bubble = content
        #endif
        bubble.contextMenu {
            if canReact, !quote.isEmpty {
                Menu("Emoji reply", systemImage: "face.smiling") {
                    ForEach(NIMFrame.reactions, id: \.self) { emoji in
                        Button { react(quote, emoji) } label: { Text(verbatim: emoji) }
                    }
                }
            }
            if canReply, !quote.isEmpty {
                Button("Reply", systemImage: "arrowshape.turn.up.left") { reply(quote) }
            }
            Button("Forward", systemImage: "arrowshape.turn.up.right", action: forward)
            Button("Copy message", systemImage: "doc.on.doc") {
                #if os(macOS)
                NSPasteboard.general.clearContents()
                NSPasteboard.general.setString(text, forType: .string)
                #else
                UIPasteboard.general.setItems([[UTType.plainText.identifier: text]], options: [.localOnly: true])
                #endif
            }
            Button("Select text", systemImage: "text.cursor", action: select)
            ShareLink(item: text) { Label("Share message", systemImage: "square.and.arrow.up") }
            Button("Delete message", systemImage: "trash", role: .destructive, action: delete)
        }
    }
}

enum MessageAction: Identifiable {
    case select(String)
    case forward(String)

    var id: String {
        switch self {
        case .select: "select"
        case .forward: "forward"
        }
    }
}

@MainActor
struct MessageActionPage: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    let action: MessageAction

    var body: some View {
        NavigationStack {
            switch action {
            case .select(let text):
                ScrollView {
                    Text(verbatim: text).textSelection(.enabled)
                        .frame(maxWidth: .infinity, alignment: .leading).padding()
                }
                .navigationTitle("Select text")
                .toolbar { ToolbarItem(placement: .cancellationAction) { Button("Done") { dismiss() } } }
            case .forward(let text):
                List(model.conversations) { contact in
                    Button {
                        Task {
                            if await model.forwardText(text, to: contact) { dismiss() }
                        }
                    } label: { ConversationLabel(contact: contact) }
                    .buttonStyle(.plain)
                }
                .overlay {
                    if model.conversations.isEmpty {
                        ContentUnavailableView("No chats yet", systemImage: "bubble.left.and.bubble.right")
                    }
                }
                .navigationTitle("Forward message")
                .toolbar { ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() } } }
            }
        }
        #if os(macOS)
        .frame(minWidth: 420, minHeight: 360)
        #endif
    }
}

struct MessageDayLabel: View {
    let date: Date

    var body: some View {
        Group {
            if Calendar.current.isDateInToday(date) { Text("Today") }
            else if Calendar.current.isDateInYesterday(date) { Text("Yesterday") }
            else { Text(date, format: .dateTime.year().month().day()) }
        }
        .font(.caption.weight(.medium))
        .foregroundStyle(.secondary)
        .padding(.vertical, 4)
        .accessibilityAddTraits(.isHeader)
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

    var preview: some View {
        VStack(alignment: .leading, spacing: 5) {
            if !text.isEmpty { Text(verbatim: text) }
            ForEach(files, id: \.self) { file in
                Label {
                    Text(verbatim: file.lastPathComponent)
                } icon: {
                    Image(systemName: UTType(filenameExtension: file.pathExtension)?.conforms(to: .image) == true ? "photo" : "doc")
                }
            }
        }
    }
}

@MainActor
struct SharedItemPicker: View {
    @Environment(AppModel.self) private var model
    let item: SharedItem
    var body: some View {
        NavigationStack {
            List {
                Section { ScrollView { item.preview }.frame(maxHeight: 160) }
                Section {
                    if model.conversations.isEmpty { Text("No chats yet") }
                    ForEach(model.conversations) { contact in
                        Button {
                            model.shareRecipient = contact
                            model.openConversation(contact.id)
                        } label: { ConversationLabel(contact: contact) }
                        .buttonStyle(.plain)
                    }
                }
            }
            .navigationTitle("Share")
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Cancel") { model.cancelShare() }
                }
            }
        }
        #if os(macOS)
        .frame(minWidth: 420, minHeight: 360)
        #endif
    }
}

@MainActor
struct SharedItemReview: View {
    @Environment(AppModel.self) private var model
    let item: SharedItem
    let recipient: Conversation

    var body: some View {
        let generation = model.verificationGeneration
        VStack(alignment: .leading) {
            ScrollView { item.preview.frame(maxWidth: .infinity, alignment: .leading) }.frame(maxHeight: 120)
            HStack {
                Button("Cancel") { model.cancelShare() }
                Button("Forward") { model.shareRecipient = nil }
                Spacer()
                Button("Send") {
                    Task { await model.submitShare(item, to: recipient, generation: generation) }
                }.disabled(model.activePeer?.id != recipient.id || model.activePeer?.root != recipient.root || model.connectionState != .connected)
            }.disabled(model.submittingShare)
        }.padding(8).background(.thinMaterial, in: RoundedRectangle(cornerRadius: 12))
    }
}
