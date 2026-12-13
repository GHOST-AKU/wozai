import Compression
import SwiftUI

private struct EmojiEntry: Identifiable, Sendable {
    let id: String
    let base: String
    let name: String
    let group: String
    let keywords: String
}

private struct EmojiCatalog: Sendable {
    let entries: [EmojiEntry]
    let representatives: [EmojiEntry]
    let variants: [String: [EmojiEntry]]

    static func read(url: URL, language: String) -> Self? {
        guard let archive = try? Data(contentsOf: url), archive.count > 18,
              archive.starts(with: [31, 139, 8, 0]) else { return nil }
        let uncompressedSize = archive.suffix(4).enumerated().reduce(0) { $0 | (Int($1.element) << (8 * $1.offset)) }
        guard uncompressedSize > 0, uncompressedSize <= 2 * 1024 * 1024 else { return nil }
        var text = Data(count: uncompressedSize)
        let actualSize = text.withUnsafeMutableBytes { decoded in
            archive.withUnsafeBytes { compressed in
                compression_decode_buffer(decoded.bindMemory(to: UInt8.self).baseAddress!, uncompressedSize,
                    compressed.bindMemory(to: UInt8.self).baseAddress!.advanced(by: 10), archive.count - 18, nil, COMPRESSION_ZLIB)
            }
        }
        guard actualSize == uncompressedSize, let table = String(data: text, encoding: .utf8) else { return nil }
        let language = language.lowercased()
        let column = language.hasPrefix("zh-hant") || language.hasPrefix("zh-tw") || language.hasPrefix("zh-hk") ? 8
            : language.hasPrefix("zh") ? 6 : language.hasPrefix("ja") ? 10 : language.hasPrefix("ko") ? 12 : 4
        let all = table.split(separator: "\n").compactMap { line -> EmojiEntry? in
            let fields = line.split(separator: "\t", omittingEmptySubsequences: false)
            guard fields.count == 14 else { return nil }
            let name = fields[column].isEmpty ? fields[4] : fields[column]
            return EmojiEntry(id: String(fields[0]), base: String(fields[3]), name: String(name),
                              group: String(fields[1]), keywords: [fields[4], fields[5], fields[column + 1]].joined(separator: " "))
        }
        var seen = Set<String>()
        let representatives = all.filter { seen.insert($0.base).inserted }
        return EmojiCatalog(entries: all, representatives: representatives, variants: Dictionary(grouping: all, by: \.base))
    }
}

@MainActor
struct EmojiPicker: View {
    @Environment(\.dismiss) private var dismiss
    @AppStorage("recentEmoji") private var storedRecents = ""
    @State private var catalog: EmojiCatalog?
    @State private var unavailable = false
    @State private var search = ""
    @State private var group: String?
    @Binding var draft: String
    #if os(iOS)
    @State private var searching = false
    @FocusState private var searchFocused: Bool
    #endif

    private let groups: [(String, LocalizedStringKey)] = [
        ("Smileys & Emotion", "Smileys"), ("People & Body", "People"), ("Animals & Nature", "Nature"),
        ("Food & Drink", "Food and drink"), ("Travel & Places", "Travel"), ("Activities", "Activities"),
        ("Objects", "Objects"), ("Symbols", "Symbols"), ("Flags", "Flags"),
    ]

    private var displayed: [EmojiEntry] {
        guard let catalog else { return [] }
        if !search.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
            return catalog.entries.filter {
                $0.name.localizedCaseInsensitiveContains(search) || $0.keywords.localizedCaseInsensitiveContains(search)
                    || $0.id.contains(search)
            }
        }
        if let group { return catalog.representatives.filter { $0.group == group } }
        return catalog.representatives
    }

    var body: some View {
        Group {
            #if os(iOS)
            VStack(spacing: 0) {
                mobileHeader
                catalogContent
            }
            #else
            NavigationStack {
                catalogContent
                    .navigationTitle("Emoji")
                    .searchable(text: $search, prompt: "Search emoji")
                    .toolbar {
                        ToolbarItem(placement: .primaryAction) {
                            Menu(content: { categoryChoices }) {
                                Label("Emoji categories", systemImage: "line.3.horizontal.decrease.circle")
                            }
                        }
                        ToolbarItem(placement: .confirmationAction) { Button("Done") { dismiss() } }
                    }
            }
            #endif
        }
        .task {
            guard catalog == nil, let url = Bundle.main.url(forResource: "catalog.tsv", withExtension: "gz") else {
                unavailable = catalog == nil
                return
            }
            let language = Bundle.main.preferredLocalizations.first ?? "en"
            let result = await Task.detached(priority: .userInitiated) { EmojiCatalog.read(url: url, language: language) }.value
            guard !Task.isCancelled else { return }
            catalog = result
            unavailable = result == nil
        }
        #if os(macOS)
        .frame(minWidth: 460, minHeight: 390)
        #endif
    }

    @ViewBuilder private var catalogContent: some View {
        if let catalog {
            let entries = displayed
            ScrollView {
                LazyVGrid(columns: [GridItem(.adaptive(minimum: 44), spacing: 6)], spacing: 6) {
                    if group == nil && search.isEmpty && !storedRecents.isEmpty {
                        Section {
                            ForEach(storedRecents.split(separator: "|"), id: \.self) { glyph in
                                let value = String(glyph)
                                Button { select(value) } label: { glyphLabel(value) }.buttonStyle(.plain)
                            }
                        } header: {
                            Text("Recent emoji").font(.footnote).foregroundStyle(.secondary)
                                .frame(maxWidth: .infinity, alignment: .leading)
                        }
                    }
                    ForEach(entries) { entry in
                        Button { select(entry.id) } label: { glyphLabel(entry.id) }
                            .buttonStyle(.plain)
                            .accessibilityLabel(Text(verbatim: entry.name))
                            .contextMenu {
                                Section {
                                    variantAction(entry)
                                    ForEach(catalog.variants[entry.base, default: []].filter { $0.id != entry.id }) { variantAction($0) }
                                } header: { Text(verbatim: entry.name) }
                            }
                    }
                }
                .padding(.horizontal).padding(.vertical, 8)
            }
            .overlay {
                if entries.isEmpty { ContentUnavailableView.search(text: search) }
            }
        } else if unavailable {
            ContentUnavailableView("Emoji are unavailable", systemImage: "face.smiling")
        } else {
            ProgressView().frame(maxWidth: .infinity, maxHeight: .infinity)
        }
    }

    @ViewBuilder private var categoryChoices: some View {
        Button("All emoji") { group = nil }
        ForEach(groups.indices, id: \.self) { index in
            Button(groups[index].1) { group = groups[index].0 }
        }
    }

    #if os(iOS)
    private var mobileHeader: some View {
        HStack(spacing: 4) {
            Button {
                if searching {
                    searchFocused = false
                    search = ""
                }
                searching.toggle()
            } label: {
                Image(systemName: searching ? "xmark" : "magnifyingglass")
                    .frame(width: 44, height: 44).contentShape(Rectangle())
            }
            .accessibilityLabel(searching ? Text("Close emoji search") : Text("Search emoji"))
            if searching {
                TextField("Search emoji", text: $search)
                    .textFieldStyle(.roundedBorder)
                    .focused($searchFocused)
                    .task { searchFocused = true }
            } else {
                Menu(content: { categoryChoices }) {
                    Label("Emoji", systemImage: "chevron.down")
                        .font(.subheadline.weight(.semibold)).frame(maxWidth: .infinity, minHeight: 44)
                        .contentShape(Rectangle())
                }
                .accessibilityLabel("Emoji categories")
            }
            Button { if !draft.isEmpty { draft.removeLast() } } label: {
                Label("Delete character", systemImage: "delete.left")
                    .labelStyle(.iconOnly).frame(width: 44, height: 44).contentShape(Rectangle())
            }
            .disabled(draft.isEmpty)
        }
        .buttonStyle(.borderless)
        .padding(.horizontal, 4)
    }
    #endif

    private func glyphLabel(_ glyph: String) -> some View {
        Text(verbatim: glyph).font(.title2).frame(minWidth: 44, minHeight: 44)
            .contentShape(Rectangle())
    }

    private func variantAction(_ entry: EmojiEntry) -> some View {
        Button { select(entry.id) } label: { Text(verbatim: entry.id + "  " + entry.name) }
    }

    private func select(_ glyph: String) {
        let recent = storedRecents.split(separator: "|").map(String.init).filter { $0 != glyph }
        storedRecents = ([glyph] + Array(recent.prefix(23))).joined(separator: "|")
        draft += glyph
    }
}

#if os(iOS)
@MainActor
struct MobileChatInput<Composer: View>: ViewModifier {
    @Binding var draft: String
    @Binding var showsEmoji: Bool
    let composer: () -> Composer
    @State private var availableHeight: CGFloat = 480
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    func body(content: Content) -> some View {
        content.safeAreaInset(edge: .bottom, spacing: 0) {
            VStack(spacing: 0) {
                composer()
                if showsEmoji {
                    MobileEmojiDock(draft: $draft, availableHeight: availableHeight) { showsEmoji = false }
                        .transition(reduceMotion ? .opacity : .move(edge: .bottom).combined(with: .opacity))
                }
            }
        }
        .onGeometryChange(for: CGFloat.self) { $0.size.height } action: { availableHeight = $0 }
        .animation(reduceMotion ? nil : .easeOut(duration: 0.18), value: showsEmoji)
    }
}

@MainActor
private struct MobileEmojiDock: View {
    @Binding var draft: String
    let availableHeight: CGFloat
    let close: () -> Void
    @State private var expanded = false
    @GestureState(resetTransaction: Transaction(animation: .easeOut(duration: 0.18)))
    private var translation: CGFloat = 0
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    private var limit: CGFloat { max(84, availableHeight - 144) }
    private var regularHeight: CGFloat { min(limit, min(300, max(168, availableHeight * 0.42))) }
    private var restingHeight: CGFloat { expanded ? limit : regularHeight }

    var body: some View {
        VStack(spacing: 0) {
            Capsule().fill(Color.secondary.opacity(0.45)).frame(width: 36, height: 4)
                .frame(maxWidth: .infinity, minHeight: 28)
                .contentShape(Rectangle())
                .gesture(DragGesture(minimumDistance: 6, coordinateSpace: .global)
                    .updating($translation) { value, offset, _ in offset = value.translation.height }
                    .onEnded { value in
                        let travel = value.predictedEndTranslation.height
                        if travel < -36 && limit > regularHeight { expanded = true }
                        if travel > 48 {
                            if expanded && restingHeight - travel > regularHeight / 2 { expanded = false }
                            else { close() }
                        }
                    })
                .accessibilityLabel("Emoji panel height")
                .accessibilityAdjustableAction { direction in
                    switch direction {
                    case .increment: if limit > regularHeight { expanded = true }
                    case .decrement: if expanded { expanded = false } else { close() }
                    @unknown default: break
                    }
                }
                .accessibilityAction(named: Text("Close emoji panel")) { close() }
            EmojiPicker(draft: $draft)
                .frame(maxWidth: 820)
        }
        .frame(height: max(28, min(limit, restingHeight - translation)), alignment: .top)
        .frame(maxWidth: .infinity)
        .background(.bar, in: UnevenRoundedRectangle(topLeadingRadius: 20, topTrailingRadius: 20))
        .clipped()
        .animation(reduceMotion ? nil : .easeOut(duration: 0.18), value: expanded)
        .transaction { if reduceMotion { $0.animation = nil } }
    }
}

@MainActor
struct MobileEmojiButton: View {
    let isOpen: Bool
    let action: () -> Void
    private var label: LocalizedStringKey { isOpen ? "Keyboard" : "Emoji" }

    var body: some View {
        Button(action: action) {
            Label(label, systemImage: isOpen ? "keyboard" : "face.smiling")
                .labelStyle(.iconOnly).font(.title3)
                .frame(width: 44, height: 44).contentShape(Rectangle())
        }
        .buttonStyle(.borderless)
        .accessibilityIdentifier("emojiPicker")
    }
}
#endif
