import SwiftUI
import WozaiCore
import ImageIO
import PhotosUI
import UniformTypeIdentifiers
#if os(iOS)
import UIKit
#else
import AppKit
#endif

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
    @AppStorage("appearance") private var appearance = "system"
    @AppStorage("accent") private var accent = AppAccent.purple
    @AppStorage("lastManualAccent") private var lastManual = AppAccent.purple
    private var systemAccent: Binding<Bool> {
        Binding(get: { accent == .system }, set: { useSystem in
            if useSystem {
                if accent != .system { lastManual = accent }
                accent = .system
            } else {
                accent = lastManual
            }
        })
    }
    @State private var name = ""
    @AppStorage("appLanguage") private var language = ""

    var body: some View {
        Form {
            Section("This device") {
                ProfileAvatarRow()
                Toggle(isOn: Binding(get: { model.shareAvatar }, set: { model.setAvatarSharing($0) })) {
                    SettingsLabel("Share avatar with connected devices", systemImage: "person.crop.circle.badge.checkmark")
                }
                HStack(spacing: 12) {
                    #if os(iOS)
                    SettingGlyph(symbol: "person.text.rectangle")
                    #endif
                    TextField("Device name", text: $name).disabled(model.busy)
                }
                Button { model.updateNickname(name) } label: {
                    SettingsLabel("Save name", systemImage: "checkmark.circle")
                }.disabled(model.busy || name == model.nickname)
                if model.busy { Text("Disconnect before changing the device name.").font(.caption).foregroundStyle(.secondary) }
            }
            Section("Appearance") {
                Picker(selection: $language) {
                    Text("System").tag("")
                    Text(verbatim: "简体中文").tag("zh-Hans")
                    Text(verbatim: "繁體中文").tag("zh-Hant")
                    Text(verbatim: "English").tag("en")
                    Text(verbatim: "日本語").tag("ja")
                    Text(verbatim: "한국어").tag("ko")
                } label: { SettingsLabel("Language", systemImage: "globe") }
                Picker(selection: $appearance) {
                    Text("System").tag("system")
                    Text("Light").tag("light")
                    Text("Dark").tag("dark")
                } label: {
                    SettingsLabel("Theme", systemImage: "circle.lefthalf.filled")
                }
                Toggle(isOn: systemAccent) {
                    SettingsLabel("System accent", systemImage: "circle.hexagongrid.fill")
                }
                AccentColorSetting(selection: $accent).disabled(accent == .system)
                AppIconSetting(accent: accent)
            }
            #if os(iOS)
            Section {
                Button { Task { await MobileMessageNotifications.enable() } } label: {
                    SettingsLabel("Message notifications", systemImage: "bell")
                }
            }
            #else
            Section {
                Button { Task { await MacAppDelegate.enable(settings: true) } } label: {
                    SettingsLabel("Message notifications", systemImage: "bell")
                }
            }
            #endif
            ReceiveFolderSettings()
            TrustedDevices()
            Section {
                Toggle(isOn: Binding(get: { model.readReceiptsEnabled }, set: { value in
                    Task { await model.setReadReceiptsEnabled(value) }
                })) {
                    SettingsLabel("Read receipts", systemImage: "checkmark.bubble")
                }.disabled(model.readSettingSaving)
                NavigationLink {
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
                } label: {
                    SettingsLabel("Privacy and security", systemImage: "lock.shield")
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
                        LabeledContent {
                            Text(String(identity.fingerprint.prefix(12))).font(.caption.monospaced())
                        } label: {
                            SettingsLabel("Device identity", systemImage: "person.badge.key")
                        }
                    }
                }
            }
            Section("About") {
                NavigationLink {
                    Form {
                        LabeledContent("NearbyIM", value: Bundle.main.object(forInfoDictionaryKey: "WOZAI_VERSION") as? String
                                       ?? Bundle.main.object(forInfoDictionaryKey: "CFBundleShortVersionString") as? String ?? "—")
                        Link(destination: URL(string: "https://github.com/GHOST-AKU/wozai")!) {
                            SettingsLabel("Source code", systemImage: "chevron.left.forwardslash.chevron.right")
                        }
                        Link(destination: URL(string: "https://github.com/GHOST-AKU/wozai/blob/main/LICENSE")!) {
                            SettingsLabel("License", systemImage: "doc.text")
                        }
                        ShareLink(item: model.networkDiagnostics) { Label("Share connection diagnostics", systemImage: "square.and.arrow.up") }
                    }.navigationTitle("About")
                } label: {
                    #if os(iOS)
                    SettingsLabel("About", systemImage: "info.circle")
                    #else
                    Label("About", systemImage: "info.circle")
                    #endif
                }
                .accessibilityIdentifier("settingsAbout")
            }
        }
        .formStyle(.grouped)
        #if os(iOS)
        .modifier(SettingsScrollEdge())
        .modifier(PrivateRequestInset())
        .mobileRootTitle("Settings")
        #else
        .navigationTitle("Settings")
        #endif
        .onAppear { name = model.nickname }
    }
}

private struct SettingsLabel: View {
    let title: LocalizedStringKey
    let systemImage: String

    init(_ title: LocalizedStringKey, systemImage: String) {
        self.title = title
        self.systemImage = systemImage
    }

    var body: some View {
        Label { Text(title) } icon: { SettingGlyph(symbol: systemImage) }
    }
}

@MainActor
private struct ProfileAvatarRow: View {
    @Environment(AppModel.self) private var model
    @State private var selection: PhotosPickerItem?
    @Environment(\.palette) private var palette
    @State private var editing: MobileProfileAvatar?
    #if os(macOS)
    @State private var importingAvatar = false
    #endif
    @State private var failed = false

    var body: some View {
        PhotosPicker(selection: $selection, matching: .images) {
            HStack(spacing: 12) {
                Group {
                    if let data = model.profileAvatar,
                       let source = CGImageSourceCreateWithData(data as CFData, nil),
                       let image = CGImageSourceCreateImageAtIndex(source, 0, nil) {
                        Image(decorative: image, scale: 1).resizable().scaledToFill()
                    } else {
                        Circle().fill(palette.fill.gradient)
                            .overlay { Image(systemName: "person.fill").font(.title).foregroundStyle(palette.ink) }
                    }
                }
                .frame(width: 60, height: 60)
                .clipShape(Circle())
                .overlay(alignment: .bottomTrailing) {
                    Image(systemName: "camera.fill").font(.caption2.bold()).foregroundStyle(palette.ink)
                        .frame(width: 23, height: 23).background(palette.fill, in: Circle())
                        .overlay { Circle().stroke(MobilePalette.card, lineWidth: 2) }
                }
                .accessibilityHidden(true)
                VStack(alignment: .leading) {
                    Text(verbatim: model.nickname).font(.title3.weight(.semibold)).foregroundStyle(.primary)
                    Text("Change avatar").font(.subheadline)
                    if !model.shareAvatar { Text("Saved on this device").font(.caption).foregroundStyle(.secondary) }
                }
                Spacer()
                if model.savingProfileAvatar { ProgressView().controlSize(.small) }
            }
        }
        #if os(macOS)
        .buttonStyle(.plain)
        #endif
        .disabled(model.savingProfileAvatar)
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
                    editing = photo
                } catch { failed = true }
            }
        }
        .sheet(item: $editing) { photo in
            AvatarEditor(source: photo.image) { data in
                try ProfileAvatarStorage.save(data)
                model.updateAvatar(data)
            }
            #if os(iOS)
            .presentationDetents([.large])
            #else
            .frame(width: 460, height: 540)
            #endif
        }
        .alert("Could not update the avatar.", isPresented: $failed) {
            Button("OK", role: .cancel) {}
        }
        #if os(macOS)
        Button("Choose image from Finder…", systemImage: "folder.badge.plus") { importingAvatar = true }
            .disabled(model.savingProfileAvatar)
            .fileImporter(isPresented: $importingAvatar, allowedContentTypes: [.image]) { result in
                guard !model.savingProfileAvatar else { return }
                guard case let .success(url) = result else { failed = true; return }
                model.savingProfileAvatar = true
                Task {
                    let access = url.startAccessingSecurityScopedResource()
                    defer {
                        if access { url.stopAccessingSecurityScopedResource() }
                        model.savingProfileAvatar = false
                    }
                    if let image = await MobileImages.shared.avatar(at: url) {
                        editing = MobileProfileAvatar(image: image)
                    } else { failed = true }
                }
            }
        #endif
        if model.profileAvatar != nil {
            Button("Use default avatar", systemImage: "person.crop.circle") {
                do {
                    try ProfileAvatarStorage.remove()
                    model.updateAvatar(nil)
                } catch { failed = true }
            }
            .disabled(model.savingProfileAvatar)
        }
    }
}

struct MobileProfileAvatar: Identifiable, Transferable {
    let id = UUID()
    let image: CGImage

    static var transferRepresentation: some TransferRepresentation {
        FileRepresentation(importedContentType: .image) { imported in
            let url = imported.file
            guard let image = await MobileImages.shared.avatar(at: url) else {
                throw CocoaError(.fileReadCorruptFile)
            }
            return MobileProfileAvatar(image: image)
        }
    }
}

#if os(iOS)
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
