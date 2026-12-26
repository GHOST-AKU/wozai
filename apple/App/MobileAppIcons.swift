import SwiftUI
#if os(iOS)
import UIKit
#else
import AppKit
#endif

private struct PaperIcon: Identifiable {
    let name: String?
    let title: LocalizedStringKey
    let mark: Color
    let paper: Color
    var id: String { name ?? "AppIcon" }

    static let original = Self(name: nil, title: "Original icon", mark: .black, paper: .white)
    static let ink = Self(name: "Paper_ink", title: "Black on white", mark: .black, paper: .white)
    static let inverse = Self(name: "Paper_inverse", title: "White on black", mark: .white, paper: .black)

    static func color(_ accent: AppAccent, vivid: Bool) -> Self {
        let prefix = vivid && AppAccent.standard.contains(accent) ? "vivid" : ""
        let sample = MobilePalette(accent, scheme: .light, vivid: vivid)
        return Self(name: "Paper_" + prefix + accent.rawValue, title: accent.title, mark: sample.fill, paper: sample.ink)
    }

    static let all: [Self] = {
        var icons: [Self] = [.original, .ink, .inverse]
        icons += AppAccent.standard.map { PaperIcon.color($0, vivid: false) }
        icons += AppAccent.standard.map { PaperIcon.color($0, vivid: true) }
        icons += AppAccent.support.map { PaperIcon.color($0, vivid: false) }
        return icons
    }()

    @ViewBuilder var image: some View {
        #if os(macOS)
        if name == nil {
            Image(nsImage: NSWorkspace.shared.icon(forFile: Bundle.main.bundlePath)).resizable()
        } else {
            Image("InkMark").resizable().foregroundStyle(mark).background(paper)
        }
        #else
        if name == nil, let primary = UIImage(named: "AppIcon60x60") ?? UIImage(named: "AppIcon76x76") {
            Image(uiImage: primary).resizable()
        } else {
            Image("InkMark").resizable().foregroundStyle(mark).background(paper)
        }
        #endif
    }
}

@MainActor
struct AppIconSetting: View {
    let accent: AppAccent
    @AppStorage("vividAccent") private var vivid = false
    #if os(iOS)
    @Environment(\.scenePhase) private var phase
    @State private var current = UIApplication.shared.alternateIconName
    private var supported: Bool { UIApplication.shared.supportsAlternateIcons }
    private let title: LocalizedStringKey = "App icon"
    #else
    @AppStorage("dockIcon") private var savedName = ""
    private var current: String? { savedName.isEmpty ? nil : savedName }
    private let supported = true
    private let title: LocalizedStringKey = "Dock icon"
    #endif
    @State private var changing = false
    @State private var failed = false
    @ScaledMetric private var minimumWidth: CGFloat = 96

    var body: some View {
        if supported {
            NavigationLink {
                ScrollView {
                    VStack(alignment: .leading, spacing: 22) {
                        if accent != .system {
                            let match = PaperIcon.color(accent, vivid: vivid)
                            Button { choose(match) } label: {
                                HStack(spacing: 12) {
                                    thumbnail(match, size: 48)
                                    VStack(alignment: .leading, spacing: 3) {
                                        Text("Use current accent").font(.headline)
                                        Text(match.title).font(.subheadline).foregroundStyle(.secondary)
                                    }
                                    Spacer()
                                    if match.name == current { Image(systemName: "checkmark") }
                                }
                                .padding().background(.background, in: RoundedRectangle(cornerRadius: 20))
                            }
                            .buttonStyle(.plain)
                        }
                        icons(title, [.original, .ink, .inverse])
                        icons("Soft", AppAccent.standard.map { .color($0, vivid: false) })
                        icons("Vivid", AppAccent.standard.map { .color($0, vivid: true) })
                        icons("Support colors", AppAccent.support.map { .color($0, vivid: false) })
                    }
                    .padding().frame(maxWidth: 720).disabled(changing)
                }
                .frame(maxWidth: .infinity)
                .background(MobilePalette.grouped)
                .navigationTitle(title)
                #if os(iOS)
                .navigationBarTitleDisplayMode(.inline)
                #endif
                .alert("Could not change the app icon.", isPresented: $failed) {
                    Button("OK", role: .cancel) {}
                }
            } label: {
                LabeledContent {
                    let icon = PaperIcon.all.first { $0.name == current } ?? .original
                    thumbnail(icon, size: 32)
                } label: {
                    Label { Text(title) } icon: { SettingGlyph(symbol: "app.badge") }
                }
            }
            #if os(iOS)
            .onChange(of: phase) { _, value in
                if value == .active { current = UIApplication.shared.alternateIconName }
            }
            #endif
        }
    }

    private func icons(_ title: LocalizedStringKey, _ choices: [PaperIcon]) -> some View {
        VStack(alignment: .leading, spacing: 12) {
            Text(title).font(.headline)
            LazyVGrid(columns: [GridItem(.adaptive(minimum: minimumWidth))], spacing: 12) {
                ForEach(choices) { icon in
                    let selected = icon.name == current
                    Button { choose(icon) } label: {
                        VStack(spacing: 8) {
                            thumbnail(icon, size: 64)
                                .overlay(alignment: .bottomTrailing) {
                                    if selected {
                                        Image(systemName: "checkmark.circle.fill").symbolRenderingMode(.palette)
                                            .foregroundStyle(.white, .blue).font(.title3)
                                            .offset(x: 4, y: 4)
                                    }
                                }
                            Text(icon.title).font(.footnote.weight(.medium)).lineLimit(2, reservesSpace: true)
                        }.frame(maxWidth: .infinity).padding(.vertical, 6)
                    }
                    .buttonStyle(.plain)
                    .accessibilityAddTraits(selected ? .isSelected : [])
                }
            }
        }
    }

    private func thumbnail(_ icon: PaperIcon, size: CGFloat) -> some View {
        let mask = RoundedRectangle(cornerRadius: size * 0.225, style: .continuous)
        return icon.image.frame(width: size, height: size).clipShape(mask)
            .overlay { mask.strokeBorder(.primary.opacity(0.12)) }.accessibilityHidden(true)
    }

    private func choose(_ icon: PaperIcon) {
        guard current != icon.name, !changing else { return }
        #if os(macOS)
        if DockIcon.apply(icon) { savedName = icon.name ?? "" }
        else { failed = true }
        #else
        changing = true
        Task {
            defer { changing = false }
            do {
                try await UIApplication.shared.setAlternateIconName(icon.name)
                current = UIApplication.shared.alternateIconName
            } catch { failed = true }
        }
        #endif
    }
}

#if os(macOS)
@MainActor
enum DockIcon {
    static func restore() {
        guard let name = UserDefaults.standard.string(forKey: "dockIcon"),
              let icon = PaperIcon.all.first(where: { $0.name == name }) else { return }
        _ = apply(icon)
    }

    // Keep the signed app bundle untouched. AppKit resets this override at termination.
    fileprivate static func apply(_ icon: PaperIcon) -> Bool {
        guard icon.name != nil else {
            NSApp.applicationIconImage = nil
            return true
        }
        let renderer = ImageRenderer(content: icon.image
            .frame(width: 824, height: 824)
            .clipShape(RoundedRectangle(cornerRadius: 186, style: .continuous))
            .shadow(color: .black.opacity(0.2), radius: 16, y: 10)
            .frame(width: 1024, height: 1024))
        guard let image = renderer.nsImage else { return false }
        NSApp.applicationIconImage = image
        return true
    }
}
#endif
