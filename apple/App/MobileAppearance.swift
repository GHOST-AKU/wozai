import SwiftUI
#if os(iOS)
import UIKit
#else
import AppKit
#endif

enum AppAccent: String, CaseIterable, Identifiable {
    case system, purple, blue, teal, green, orange, rose
    case miku, rin, len, luka, kaito, meiko, tianyi, yanhe, ling, longya, moke, moxian

    var id: Self { self }
    static let standard: [Self] = [.purple, .blue, .teal, .green, .orange, .rose]
    static let support = allCases.filter { $0 != .system && !standard.contains($0) }

    var title: LocalizedStringKey {
        switch self {
        case .system: return "System accent"
        case .purple: return "Wisteria"
        case .blue: return "Lagoon"
        case .teal: return "Mint"
        case .green: return "Moss"
        case .orange: return "Apricot"
        case .rose: return "Rose"
        case .miku: return "Hatsune Miku"
        case .rin: return "Kagamine Rin"
        case .len: return "Kagamine Len"
        case .luka: return "Megurine Luka"
        case .kaito: return "KAITO"
        case .meiko: return "MEIKO"
        case .tianyi: return "Luo Tianyi"
        case .yanhe: return "Yanhe"
        case .ling: return "Yuezheng Ling"
        case .longya: return "Yuezheng Longya"
        case .moke: return "Zhiyu Moke"
        case .moxian: return "Mo Qingxian"
        }
    }

    func rgb(dark: Bool, vivid: Bool) -> UInt32 {
        switch self {
        case .system: return dark ? 0x0A84FF : 0x007AFF
        case .purple: return vivid ? (dark ? 0xB58AFF : 0x7341DD) : (dark ? 0xCEBDFF : 0x6148A0)
        case .blue: return vivid ? (dark ? 0x65B6FF : 0x005BEA) : (dark ? 0xA9C7FF : 0x315BA2)
        case .teal: return vivid ? (dark ? 0x39D9C5 : 0x007568) : (dark ? 0x76D9C7 : 0x006A60)
        case .green: return vivid ? (dark ? 0x64DA80 : 0x147840) : (dark ? 0xACD68B : 0x466525)
        case .orange: return vivid ? (dark ? 0xFFA24D : 0xC24600) : (dark ? 0xFFB68A : 0x934916)
        case .rose: return vivid ? (dark ? 0xFF80BB : 0xD20064) : (dark ? 0xFFB1CA : 0x934062)
        case .miku: return 0x39C5BB
        case .rin: return 0xFFA500
        case .len: return 0xFFE211
        case .luka: return 0xFFC0CB
        case .kaito: return 0x0000FF
        case .meiko: return 0xD80000
        case .tianyi: return 0x66CCFF
        case .yanhe: return 0x00FFCC
        case .ling: return 0xEE0000
        case .longya: return 0x006666
        case .moke: return 0x0080FF
        case .moxian: return 0xFFFF00
        }
    }
}

struct MobilePalette {
    let fill: Color
    let ink: Color
    let tint: Color
    let paper: Color
    let received: Color

    #if os(macOS)
    static let card = Color(nsColor: .controlBackgroundColor)
    static let grouped = Color(nsColor: .windowBackgroundColor)
    static let disabled = Color(nsColor: .quaternaryLabelColor)
    #else
    static let card = Color(uiColor: .secondarySystemGroupedBackground)
    static let grouped = Color(uiColor: .systemGroupedBackground)
    static let disabled = Color(uiColor: .systemGray5)
    #endif

    init(_ accent: AppAccent, scheme: ColorScheme, vivid: Bool) {
        let dark = scheme == .dark
        let hex = accent.rgb(dark: dark, vivid: vivid)
        var r = Double((hex >> 16) & 255) / 255
        var g = Double((hex >> 8) & 255) / 255
        var b = Double(hex & 255) / 255
        #if os(macOS)
        if accent == .system {
            let appearance = NSAppearance(named: dark ? .darkAqua : .aqua)
            appearance?.performAsCurrentDrawingAppearance {
                if let color = NSColor.controlAccentColor.usingColorSpace(.sRGB) {
                    r = Double(color.redComponent)
                    g = Double(color.greenComponent)
                    b = Double(color.blueComponent)
                }
            }
        }
        #endif
        func linear(_ c: Double) -> Double {
            c <= 0.04045 ? c / 12.92 : pow((c + 0.055) / 1.055, 2.4)
        }
        func luminance(_ r: Double, _ g: Double, _ b: Double) -> Double {
            linear(r) * 0.2126 + linear(g) * 0.7152 + linear(b) * 0.0722
        }
        #if os(macOS)
        fill = Color(.sRGB, red: r, green: g, blue: b)
        #else
        fill = accent == .system ? Color(uiColor: .systemBlue) : Color(.sRGB, red: r, green: g, blue: b)
        #endif
        ink = luminance(r, g, b) > 0.179 ? .black : .white

        // Preserve the exact fill. Adjust only small controls and text on neutral surfaces.
        var readable = fill
        for step in 0...20 {
            let amount = Double(step) / 20
            func mix(_ value: Double) -> Double { value * (1 - amount) + (dark ? amount : 0) }
            let light = luminance(mix(r), mix(g), mix(b))
            if dark ? light >= 0.33 : light <= 0.135 {
                readable = Color(.sRGB, red: mix(r), green: mix(g), blue: mix(b))
                break
            }
        }
        tint = readable
        let base = dark ? 0.0 : 1.0
        func wash(_ channel: Double) -> Double { base * 0.955 + channel * 0.045 }
        #if os(macOS)
        let neutral = Color(nsColor: .textBackgroundColor)
        received = Color(.sRGB, white: dark ? 0.19 : 0.92)
        #else
        let neutral = Color(uiColor: .systemBackground)
        received = Color(uiColor: dark ? .tertiarySystemBackground : .secondarySystemBackground)
        #endif
        paper = vivid ? neutral : Color(.sRGB, red: wash(r), green: wash(g), blue: wash(b))
    }
}

private struct MobilePaletteKey: EnvironmentKey {
    static let defaultValue = MobilePalette(.purple, scheme: .light, vivid: false)
}
extension EnvironmentValues {
    var palette: MobilePalette {
        get { self[MobilePaletteKey.self] }
        set { self[MobilePaletteKey.self] = newValue }
    }
}

struct MessageSurface: ViewModifier {
    @Environment(\.palette) private var palette
    let outgoing: Bool
    func body(content: Content) -> some View {
        content
            .foregroundStyle(outgoing ? palette.ink : Color.primary)
            .tint(outgoing ? palette.ink : palette.tint)
            .padding(.horizontal, 14).padding(.vertical, 9)
            .background(outgoing ? palette.fill : palette.received, in: UnevenRoundedRectangle(
                topLeadingRadius: 20, bottomLeadingRadius: outgoing ? 20 : 6,
                bottomTrailingRadius: outgoing ? 6 : 20, topTrailingRadius: 20, style: .continuous))
    }
}

struct ContactMonogram: View {
    @Environment(\.palette) private var palette
    let name: String
    let size: CGFloat
    let connected: Bool

    var body: some View {
        let initial = name.trimmingCharacters(in: .whitespacesAndNewlines).prefix(1)
        Circle().fill(palette.fill)
            .frame(width: size, height: size)
            .overlay {
                Text(verbatim: initial.isEmpty ? "?" : initial.uppercased())
                    .font(.system(size: size * 0.44, weight: .semibold, design: .rounded))
                    .foregroundStyle(palette.ink).lineLimit(1).minimumScaleFactor(0.7)
            }
            .overlay(alignment: .bottomTrailing) {
                if connected {
                    Circle().fill(.green).frame(width: size * 0.3, height: size * 0.3)
                        .overlay { Circle().strokeBorder(palette.paper, lineWidth: 2) }
                }
            }
            .accessibilityHidden(true)
    }
}

struct MobileSendSymbol: View {
    @Environment(\.isEnabled) private var enabled
    @Environment(\.palette) private var palette
    @Environment(\.accessibilityReduceMotion) private var reduce
    let title: LocalizedStringKey
    var connected = true

    var body: some View {
        Label(title, systemImage: connected ? "arrow.up" : "clock.arrow.circlepath")
            .labelStyle(.iconOnly).font(.body.bold())
            .foregroundStyle(enabled ? palette.ink : Color.secondary)
            .frame(width: 34, height: 34)
            .background(enabled ? palette.fill : MobilePalette.disabled, in: Circle())
            .frame(width: 44, height: 44).contentShape(Rectangle())
            .animation(reduce ? nil : .snappy(duration: 0.2), value: enabled)
    }
}

struct SettingGlyph: View {
    let symbol: String
    @Environment(\.palette) private var palette

    private var color: Color {
        switch symbol {
        case "circle.lefthalf.filled": return .indigo
        case "circle.hexagongrid.fill": return .cyan
        case "person.text.rectangle": return .brown
        case "bell": return .red
        case "lock.shield": return .blue
        case "checkmark.bubble": return .green
        case "folder": return .orange
        case "person.badge.key": return .teal
        case "app.badge": return .purple
        case "paintpalette": return palette.fill
        case "checkmark.circle": return .mint
        default: return .gray
        }
    }

    var body: some View {
        Image(systemName: symbol).font(.system(size: 15, weight: .semibold))
            .foregroundStyle(symbol == "paintpalette" ? palette.ink : Color.white)
            .frame(width: 29, height: 29)
            .background(color.gradient, in: RoundedRectangle(cornerRadius: 7, style: .continuous))
            .accessibilityHidden(true)
    }
}

struct AccentColorSetting: View {
    @Binding var selection: AppAccent
    @Environment(\.palette) private var palette
    var body: some View {
        NavigationLink {
            PalettePicker(selection: $selection)
        } label: {
            LabeledContent {
                HStack(spacing: 6) {
                    Circle().fill(palette.fill).frame(width: 16, height: 16)
                    Text(selection.title)
                }
            } label: {
                Label { Text("Accent color") } icon: { SettingGlyph(symbol: "paintpalette") }
            }
        }
    }
}

private struct PalettePicker: View {
    @Binding var selection: AppAccent
    @AppStorage("vividAccent") private var vivid = false
    @Environment(\.colorScheme) private var scheme
    @Environment(\.palette) private var palette
    @Environment(\.accessibilityReduceMotion) private var reduce
    #if os(iOS)
    @Environment(\.verticalSizeClass) private var heightClass
    @Environment(\.dynamicTypeSize) private var typeSize
    @ScaledMetric private var minimumWidth: CGFloat = 94
    private var pinned: Bool { heightClass != .compact && !typeSize.isAccessibilitySize }
    #else
    private let minimumWidth: CGFloat = 98
    private let pinned = true
    #endif

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 22) {
                if !pinned { preview }
                Picker("Color style", selection: $vivid) {
                    Text("Soft").tag(false)
                    Text("Vivid").tag(true)
                }.pickerStyle(.segmented)
                colors("Accent color", AppAccent.standard)
                colors("Support colors", AppAccent.support)
            }.padding().frame(maxWidth: 720)
        }
        .frame(maxWidth: .infinity)
        .safeAreaInset(edge: .top, spacing: 0) {
            if pinned {
                preview.padding(.horizontal).padding(.vertical, 8).frame(maxWidth: 720)
                    .frame(maxWidth: .infinity).background(.bar)
            }
        }
        .background(MobilePalette.grouped)
        .navigationTitle("Accent color")
        #if os(iOS)
        .navigationBarTitleDisplayMode(.inline)
        .modifier(PrivateRequestInset())
        #endif
    }

    private var preview: some View {
        VStack(spacing: 10) {
            Text("Are you nearby?").modifier(MessageSurface(outgoing: false))
                .frame(maxWidth: .infinity, alignment: .leading)
            HStack(alignment: .bottom, spacing: 8) {
                Text("I’m here!").modifier(MessageSurface(outgoing: true))
                MobileSendSymbol(title: "Send")
            }.frame(maxWidth: .infinity, alignment: .trailing)
        }
        .padding(18)
        .background(palette.paper, in: RoundedRectangle(cornerRadius: 24, style: .continuous))
        .animation(reduce ? nil : .easeInOut(duration: 0.2), value: selection)
        .accessibilityElement(children: .combine)
    }

    private func colors(_ title: LocalizedStringKey, _ options: [AppAccent]) -> some View {
        VStack(alignment: .leading, spacing: 12) {
            Text(title).font(.headline)
            LazyVGrid(columns: [GridItem(.adaptive(minimum: minimumWidth), spacing: 10)], spacing: 10) {
                ForEach(options) { option in
                    let sample = MobilePalette(option, scheme: scheme, vivid: vivid)
                    let selected = selection == option
                    Button {
                        selection = option
                    } label: {
                        VStack(spacing: 8) {
                            Circle().fill(sample.fill).frame(width: 46, height: 46)
                                .overlay {
                                    if selected {
                                        Image(systemName: "checkmark").font(.headline.bold()).foregroundStyle(sample.ink)
                                    }
                                }
                            Text(option.title).font(.footnote.weight(.medium))
                                .lineLimit(2, reservesSpace: true).multilineTextAlignment(.center)
                        }
                        .padding(.vertical, 12).frame(maxWidth: .infinity)
                        .background(MobilePalette.card,
                                    in: RoundedRectangle(cornerRadius: 18, style: .continuous))
                        .overlay {
                            if selected { RoundedRectangle(cornerRadius: 18).strokeBorder(sample.tint, lineWidth: 2) }
                        }
                    }
                    .buttonStyle(.plain)
                    .accessibilityAddTraits(selected ? .isSelected : [])
                }
            }
        }
        #if os(iOS)
        .sensoryFeedback(.selection, trigger: selection) { _, value in options.contains(value) }
        #endif
    }
}
