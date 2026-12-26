import SwiftUI
import WozaiCore
import UniformTypeIdentifiers
#if os(macOS)
import AppKit
#else
import UIKit
#endif

struct QuotedMessageBody: View {
    let bodyText: String
    var jump: (() -> Void)? = nil
    @State private var expanded = false
    @ScaledMetric(relativeTo: .body) private var measurementThreshold: CGFloat = 105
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
            let threshold = measurementThreshold
            text.lineLimit(expanded ? nil : 10)
                .onGeometryChange(for: CGFloat.self) { geometry in
                    // Short rows need no second layout or per-row height update.
                    geometry.size.height >= threshold ? geometry.size.height : 0
                } action: { height in
                    if !expanded { limitedHeight = height }
                }
                .background {
                    if limitedHeight > 0 && !expanded {
                        text.fixedSize(horizontal: false, vertical: true)
                            .hidden().accessibilityHidden(true)
                            .onGeometryChange(for: CGFloat.self) { $0.size.height } action: { fullHeight = $0 }
                    }
                }
            if expanded || (limitedHeight > 0 && fullHeight > limitedHeight + 0.5) {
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
        // On iOS the system context menu already animates the press. An extra long
        // press recognizer on every row competes with the timeline's pan gesture.
        content
            #if os(macOS)
            .scaleEffect(pressed && !reduce ? 0.965 : 1)
            .animation(reduce ? nil : .spring(response: 0.22, dampingFraction: 0.72), value: pressed)
            .simultaneousGesture(LongPressGesture(minimumDuration: 0.45).updating($pressed) { value, state, _ in state = value })
            #endif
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
    var edit: (() -> Void)? = nil
    var recall: (() -> Void)? = nil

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
            if let edit { Button("Edit message", systemImage: "pencil", action: edit) }
            if let recall { Button("Recall message", systemImage: "arrow.uturn.backward", action: recall) }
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

extension SharedItem {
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
