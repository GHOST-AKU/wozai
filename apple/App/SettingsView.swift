import SwiftUI
import WozaiCore
#if os(iOS)
import ImageIO
import PhotosUI
import UIKit
import UniformTypeIdentifiers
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
    // Preset tint roles match Android Next.
    func color(_ scheme: ColorScheme) -> Color {
        let rgb: UInt32
        switch self {
        case .system:
            #if os(iOS)
            // Resolve the app's default accent independently of the active preset's tint.
            return Color("AccentColor")
            #else
            return .accentColor
            #endif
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
    #if os(macOS)
    @Environment(\.colorScheme) private var colorScheme
    #endif
    @AppStorage("appearance") private var appearance = "system"
    @AppStorage("accent") private var accent = AppAccent.purple
    @State private var name = ""

    var body: some View {
        Form {
            Section("This device") {
                #if os(iOS)
                ProfileAvatarRow()
                #endif
                HStack(spacing: 12) {
                    #if os(iOS)
                    Image(systemName: "person.text.rectangle").foregroundStyle(.secondary).accessibilityHidden(true)
                    #endif
                    TextField("Device name", text: $name).disabled(model.busy)
                }
                Button { model.updateNickname(name) } label: {
                    SettingsLabel("Save name", systemImage: "checkmark.circle")
                }.disabled(model.busy || name == model.nickname)
                if model.busy { Text("Disconnect before changing the device name.").font(.caption).foregroundStyle(.secondary) }
            }
            Section("Appearance") {
                Picker(selection: $appearance) {
                    Text("System").tag("system")
                    Text("Light").tag("light")
                    Text("Dark").tag("dark")
                } label: {
                    SettingsLabel("Theme", systemImage: "circle.lefthalf.filled")
                }
                #if os(iOS)
                AccentColorSetting(selection: $accent)
                #else
                Picker("Accent color", selection: $accent) {
                    ForEach(AppAccent.allCases) { swatch in
                        Label { Text(swatch.title) } icon: {
                            Image(systemName: "circle.fill").foregroundStyle(swatch.color(colorScheme))
                        }.tag(swatch)
                    }
                }
                #endif
            }
            #if os(iOS)
            Section {
                Button { Task { await MobileMessageNotifications.enable() } } label: {
                    SettingsLabel("Message notifications", systemImage: "bell")
                }
            }
            #endif
            ReceiveFolderSettings()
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
                } label: { Label("About", systemImage: "info.circle") }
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
        #if os(iOS)
        Label(title, systemImage: systemImage)
        #else
        Text(title)
        #endif
    }
}

#if os(iOS)
private struct AccentColorSetting: View {
    @Binding var selection: AppAccent
    @Environment(\.colorScheme) private var colorScheme
    @Environment(\.wozaiAccent) private var accent

    var body: some View {
        NavigationLink {
            List(AppAccent.allCases) { swatch in
                Button { selection = swatch } label: {
                    HStack(spacing: 12) {
                        colorPreview(swatch)
                        Text(swatch.title)
                        Spacer()
                        if selection == swatch {
                            Image(systemName: "checkmark")
                                .fontWeight(.semibold)
                                .foregroundStyle(accent)
                                .accessibilityHidden(true)
                        }
                    }
                    .frame(minHeight: 36)
                    .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .accessibilityAddTraits(selection == swatch ? .isSelected : [])
            }
            .listStyle(.insetGrouped)
            .modifier(PrivateRequestInset())
            .navigationTitle("Accent color")
            .navigationBarTitleDisplayMode(.inline)
        } label: {
            LabeledContent {
                HStack(spacing: 6) {
                    colorPreview(selection)
                    Text(selection.title)
                }
            } label: {
                Label("Accent color", systemImage: "paintpalette")
            }
        }
    }

    private func colorPreview(_ swatch: AppAccent) -> some View {
        Circle()
            .fill(swatch.color(colorScheme))
            .frame(width: 18, height: 18)
            .overlay { Circle().strokeBorder(.primary.opacity(0.12)) }
            .accessibilityHidden(true)
    }
}

@MainActor
private struct ProfileAvatarRow: View {
    @Environment(AppModel.self) private var model
    @State private var selection: PhotosPickerItem?
    @State private var failed = false

    var body: some View {
        PhotosPicker(selection: $selection, matching: .images) {
            HStack(spacing: 12) {
                Group {
                    if let data = model.profileAvatar, let image = UIImage(data: data) {
                        Image(uiImage: image).resizable().scaledToFill()
                    } else {
                        Image(systemName: "person.crop.circle.fill").resizable().scaledToFit()
                            .symbolRenderingMode(.hierarchical)
                    }
                }
                .frame(width: 44, height: 44)
                .clipShape(Circle())
                .accessibilityHidden(true)
                VStack(alignment: .leading) {
                    Text("Change avatar")
                    Text("Saved on this device").font(.caption).foregroundStyle(.secondary)
                }
                Spacer()
                if model.savingProfileAvatar { ProgressView().controlSize(.small) }
            }
        }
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
                    try MobileProfileAvatar.save(photo.data)
                    model.profileAvatar = photo.data
                } catch { failed = true }
            }
        }
        .alert("Could not update the avatar.", isPresented: $failed) {
            Button("OK", role: .cancel) {}
        }
        if model.profileAvatar != nil {
            Button("Use default avatar", systemImage: "person.crop.circle") {
                do {
                    try MobileProfileAvatar.remove()
                    model.profileAvatar = nil
                } catch { failed = true }
            }
            .disabled(model.savingProfileAvatar)
        }
    }
}

struct MobileProfileAvatar: Transferable {
    let data: Data

    static var transferRepresentation: some TransferRepresentation {
        FileRepresentation(importedContentType: .image) { imported in
            guard let image = localImageThumbnail(at: imported.file, maximumPixelSize: 512) else {
                throw CocoaError(.fileReadCorruptFile)
            }
            let side = min(image.width, image.height)
            let crop = CGRect(x: (image.width - side) / 2, y: (image.height - side) / 2, width: side, height: side)
            let data = NSMutableData()
            guard let square = image.cropping(to: crop),
                  let output = CGImageDestinationCreateWithData(data, UTType.jpeg.identifier as CFString, 1, nil) else {
                throw CocoaError(.fileWriteUnknown)
            }
            CGImageDestinationAddImage(output, square, [kCGImageDestinationLossyCompressionQuality: 0.88] as CFDictionary)
            guard CGImageDestinationFinalize(output) else { throw CocoaError(.fileWriteUnknown) }
            return MobileProfileAvatar(data: data as Data)
        }
    }

    private static func file(createDirectory: Bool = false) throws -> URL {
        let directory = try FileManager.default.url(for: .applicationSupportDirectory, in: .userDomainMask,
                                                     appropriateFor: nil, create: createDirectory)
            .appendingPathComponent("NearbyIM", isDirectory: true)
        if createDirectory { try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true) }
        return directory.appendingPathComponent("profile-avatar.jpg")
    }

    static func load() -> Data? {
        guard let url = try? file(), let size = try? url.resourceValues(forKeys: [.fileSizeKey]).fileSize,
              size > 0, size <= 1_048_576 else { return nil }
        return try? Data(contentsOf: url)
    }

    static func save(_ data: Data) throws { try data.write(to: file(createDirectory: true), options: .atomic) }

    static func remove() throws {
        do { try FileManager.default.removeItem(at: file()) }
        catch let error as CocoaError where error.code == .fileNoSuchFile {}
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
