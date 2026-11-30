import SwiftUI
import WozaiCore
import ImageIO
import UniformTypeIdentifiers
#if os(macOS)
import AppKit
#else
import PhotosUI
import UIKit
#endif

enum AppAccent: String, CaseIterable, Identifiable {
    case system, purple, blue, teal, orange
    var id: Self { self }
    var title: LocalizedStringKey {
        switch self {
        case .system: return "System accent"
        case .purple: return "Purple"
        case .blue: return "Blue"
        case .teal: return "Teal"
        case .orange: return "Orange"
        }
    }
    // Preset tint roles match Android Next. System accent follows the native platform.
    func color(_ scheme: ColorScheme) -> Color {
        let rgb: UInt32
        switch self {
        case .system: return .accentColor
        case .purple: rgb = scheme == .dark ? 0xD8BFFF : 0x624398
        case .blue: rgb = scheme == .dark ? 0xAAC9FF : 0x185BAA
        case .teal: rgb = scheme == .dark ? 0x85D6C8 : 0x006B61
        case .orange: rgb = scheme == .dark ? 0xFFB783 : 0x984500
        }
        return Color(red: Double((rgb >> 16) & 255) / 255, green: Double((rgb >> 8) & 255) / 255,
                     blue: Double(rgb & 255) / 255)
    }
}

private struct WozaiAccentKey: EnvironmentKey { static let defaultValue = Color.accentColor }
extension EnvironmentValues {
    var wozaiAccent: Color {
        get { self[WozaiAccentKey.self] }
        set { self[WozaiAccentKey.self] = newValue }
    }
}

@MainActor
struct SettingsView: View {
    @Environment(AppModel.self) private var model
    @Environment(\.colorScheme) private var colorScheme
    @AppStorage("appearance") private var appearance = "system"
    @AppStorage("accent") private var accent = AppAccent.purple
    @State private var name = ""

    var body: some View {
        Form {
            Section("This device") {
                ProfileAvatarRow()
                TextField("Device name", text: $name).disabled(model.busy)
                Button("Save name") { model.updateNickname(name) }.disabled(model.busy || name == model.nickname)
                if model.busy { Text("Disconnect before changing the device name.").font(.caption).foregroundStyle(.secondary) }
            }
            Section("Appearance") {
                Picker("Theme", selection: $appearance) {
                    Text("System").tag("system")
                    Text("Light").tag("light")
                    Text("Dark").tag("dark")
                }
                Picker("Accent color", selection: $accent) {
                    ForEach(AppAccent.allCases) { swatch in
                        Label { Text(swatch.title) } icon: {
                            Image(systemName: "circle.fill").foregroundStyle(swatch.color(colorScheme))
                        }.tag(swatch)
                    }
                }
            }
            ReceiveFolderSettings()
            Section {
                Toggle("Read receipts", isOn: Binding(get: { model.readReceiptsEnabled }, set: { value in Task { await model.setReadReceiptsEnabled(value) } })).disabled(model.readSettingSaving)
                NavigationLink("Privacy and security") {
                    Form {
                        Section("Read receipts") {
                            Text("Read receipts are exchanged only when both people enable them. Turning this off stops new read receipts; previously confirmed receipts remain.")
                        }
                        Section("Privacy") {
                            Text("No account, cloud chat server, or telemetry.")
                            Text("Messages stay on this device. Transport encryption does not encrypt the local chat database.")
                        }
                    }
                    .navigationTitle("Privacy and security")
                }
            } header: {
                Text("Privacy")
            } footer: {
                Text("Read receipts require both devices to opt in.")
            }
            if let identity = model.identity {
                Section {
                    NavigationLink {
                        Form {
                            Section("Device identity") {
                                let fingerprint = identity.fingerprint
                                Text(verbatim: fingerprint).font(.callout.monospaced()).textSelection(.enabled)
                                ShareLink(item: fingerprint) { Label("Share device fingerprint", systemImage: "square.and.arrow.up") }
                                Text("The signing identity stays in this device’s Keychain. Remembering a peer does not automatically verify its owner.")
                                    .font(.footnote).foregroundStyle(.secondary)
                            }
                        }
                        .navigationTitle("Device identity")
                    } label: {
                        LabeledContent("Device identity") { Text(String(identity.fingerprint.prefix(12))).font(.caption.monospaced()) }
                    }
                }
            }
            Section("About") {
                NavigationLink {
                    Form {
                        LabeledContent("NearbyIM", value: Bundle.main.object(forInfoDictionaryKey: "WOZAI_VERSION") as? String
                                       ?? Bundle.main.object(forInfoDictionaryKey: "CFBundleShortVersionString") as? String ?? "—")
                        Link("Source code", destination: URL(string: "https://github.com/GHOST-AKU/wozai")!)
                        Link("License", destination: URL(string: "https://github.com/GHOST-AKU/wozai/blob/main/LICENSE")!)
                        ShareLink(item: model.networkDiagnostics) { Label("Share connection diagnostics", systemImage: "square.and.arrow.up") }
                    }.navigationTitle("About")
                } label: { Label("About", systemImage: "info.circle") }
                .accessibilityIdentifier("settingsAbout")
            }
        }
        .formStyle(.grouped)
        #if os(iOS)
        .modifier(SettingsScrollEdge())
        .modifier(PrivateRequestInset())
        .navigationBarTitleDisplayMode(.inline)
        #endif
        .navigationTitle("Settings")
        .onAppear { name = model.nickname }
    }
}

@MainActor
private struct ProfileAvatarRow: View {
    @Environment(AppModel.self) private var model
    #if os(macOS)
    @State private var choosing = false
    #else
    @State private var selection: PhotosPickerItem?
    #endif
    @State private var failed = false

    var body: some View {
        picker
            .disabled(model.savingProfileAvatar)
            .alert("Could not update the avatar.", isPresented: $failed) {
                Button("OK", role: .cancel) {}
            }
        if model.profileAvatar != nil {
            Button("Use default avatar") {
                do {
                    try ProfileAvatar.remove()
                    model.profileAvatar = nil
                } catch { failed = true }
            }
            .disabled(model.savingProfileAvatar)
        }
    }

    @ViewBuilder private var picker: some View {
        #if os(macOS)
        Button { choosing = true } label: { label }
            .accessibilityIdentifier("changeAvatar")
            .fileImporter(isPresented: $choosing, allowedContentTypes: [.image]) { result in
                guard case let .success(url) = result else { return }
                model.savingProfileAvatar = true
                Task {
                    defer { model.savingProfileAvatar = false }
                    do {
                        model.profileAvatar = try await Task.detached {
                            let accessed = url.startAccessingSecurityScopedResource()
                            defer { if accessed { url.stopAccessingSecurityScopedResource() } }
                            let data = try ProfileAvatar.thumbnail(at: url)
                            try ProfileAvatar.save(data)
                            return data
                        }.value
                    } catch { failed = true }
                }
            }
        #else
        PhotosPicker(selection: $selection, matching: .images) { label }
            .onChange(of: selection) { _, item in
                guard let item, !model.savingProfileAvatar else { return }
                selection = nil
                model.savingProfileAvatar = true
                Task {
                    defer { model.savingProfileAvatar = false }
                    do {
                        guard let photo = try await item.loadTransferable(type: MobileProfileAvatar.self) else {
                            throw CocoaError(.fileReadCorruptFile)
                        }
                        try ProfileAvatar.save(photo.data)
                        model.profileAvatar = photo.data
                    } catch { failed = true }
                }
            }
        #endif
    }

    private var label: some View {
        HStack(spacing: 12) {
            Group {
                if let image { image.resizable().scaledToFill() }
                else {
                    Image(systemName: "person.crop.circle.fill").resizable().scaledToFit()
                        .symbolRenderingMode(.hierarchical)
                }
            }
            .frame(width: 44, height: 44).clipShape(Circle()).accessibilityHidden(true)
            VStack(alignment: .leading) {
                Text("Change avatar")
                Text("Saved on this device").font(.caption).foregroundStyle(.secondary)
            }
            Spacer()
            if model.savingProfileAvatar { ProgressView().controlSize(.small) }
        }
    }

    private var image: Image? {
        guard let data = model.profileAvatar else { return nil }
        #if os(macOS)
        return NSImage(data: data).map { Image(nsImage: $0) }
        #else
        return UIImage(data: data).map { Image(uiImage: $0) }
        #endif
    }
}

#if os(iOS)
private struct MobileProfileAvatar: Transferable {
    let data: Data
    static var transferRepresentation: some TransferRepresentation {
        FileRepresentation(importedContentType: .image) { imported in
            MobileProfileAvatar(data: try ProfileAvatar.thumbnail(at: imported.file))
        }
    }
}

private struct SettingsScrollEdge: ViewModifier {
    func body(content: Content) -> some View {
        if #available(iOS 26, *) {
            // Let UIKit draw the scroll boundary under the floating system tab bar.
            content.scrollEdgeEffectStyle(.hard, for: .bottom)
        } else {
            content
        }
    }
}
#endif
