#if os(iOS)
import SwiftUI
import UIKit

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
        if name == nil, let primary = UIImage(named: "AppIcon60x60") ?? UIImage(named: "AppIcon76x76") {
            Image(uiImage: primary).resizable()
        } else {
            Image("InkMark").resizable().foregroundStyle(mark).background(paper)
        }
    }
}

@MainActor
struct AppIconSetting: View {
    let accent: AppAccent
    @AppStorage("vividAccent") private var vivid = false
    @Environment(\.scenePhase) private var phase
    @State private var current = UIApplication.shared.alternateIconName
    @State private var changing = false
    @State private var failed = false
    @ScaledMetric private var minimumWidth: CGFloat = 96

    var body: some View {
        if UIApplication.shared.supportsAlternateIcons {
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
                        icons("App icon", [.original, .ink, .inverse])
                        icons("Soft", AppAccent.standard.map { .color($0, vivid: false) })
                        icons("Vivid", AppAccent.standard.map { .color($0, vivid: true) })
                        icons("Support colors", AppAccent.support.map { .color($0, vivid: false) })
                    }
                    .padding().frame(maxWidth: 720).disabled(changing)
                }
                .frame(maxWidth: .infinity)
                .background(Color(uiColor: .systemGroupedBackground))
                .navigationTitle("App icon")
                .navigationBarTitleDisplayMode(.inline)
                .alert("Could not change the app icon.", isPresented: $failed) {
                    Button("OK", role: .cancel) {}
                }
            } label: {
                LabeledContent {
                    let icon = PaperIcon.all.first { $0.name == current } ?? .original
                    thumbnail(icon, size: 32)
                } label: {
                    Label { Text("App icon") } icon: { SettingGlyph(symbol: "app.badge") }
                }
            }
            .onChange(of: phase) { _, value in
                if value == .active { current = UIApplication.shared.alternateIconName }
            }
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
        changing = true
        Task {
            defer { changing = false }
            do {
                try await UIApplication.shared.setAlternateIconName(icon.name)
                current = UIApplication.shared.alternateIconName
            } catch { failed = true }
        }
    }
}
#endif
