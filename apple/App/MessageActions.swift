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

    var body: some View {
        let message = QuotedText.split(bodyText)
        VStack(alignment: .leading, spacing: 4) {
            if let quote = message?.quote {
                Text(verbatim: quote).font(.caption).lineLimit(2)
                    .padding(.horizontal, 8).padding(.vertical, 4)
                    .background(.primary.opacity(0.08), in: RoundedRectangle(cornerRadius: 6))
            }
            Text(verbatim: message?.body ?? bodyText)
        }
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
                    ForEach(["❤️", "👍", "😂", "😮", "😢", "🙏"], id: \.self) { emoji in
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
