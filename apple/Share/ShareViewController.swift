import SwiftUI
import UniformTypeIdentifiers
#if os(macOS)
import AppKit
typealias PlatformController = NSViewController
#else
import UIKit
typealias PlatformController = UIViewController
#endif

@MainActor
final class ShareViewController: PlatformController {
    override func loadView() {
        let prompt = SharePrompt { [weak self] in
            self?.extensionContext?.cancelRequest(withError: CocoaError(.userCancelled))
        } receive: { [weak self] in
            guard let context = self?.extensionContext else { throw CocoaError(.fileReadUnknown) }
            let items = context.inputItems.compactMap { $0 as? NSExtensionItem }
            try await ShareImport.stage(items.flatMap { $0.attachments ?? [] })
            context.completeRequest(returningItems: nil)
        }
        #if os(macOS)
        view = NSHostingView(rootView: prompt)
        preferredContentSize = NSSize(width: 380, height: 210)
        #else
        let host = UIHostingController(rootView: prompt)
        addChild(host)
        view = host.view
        host.didMove(toParent: self)
        #endif
    }
}

private struct SharePrompt: View {
    let cancel: () -> Void
    let receive: () async throws -> Void
    @State private var busy = false
    @State private var error: String?
    var body: some View {
        VStack(spacing: 18) {
            Text(verbatim: "NearbyIM").font(.title2.bold())
            Text("Open NearbyIM after importing to choose a chat and review before sending.")
            if let error { Text(verbatim: error).foregroundStyle(.red) }
            if busy { ProgressView() }
            HStack {
                Button("Cancel", action: cancel)
                Button("Import") {
                    busy = true
                    Task {
                        do { try await receive() }
                        catch { self.error = error.localizedDescription; busy = false }
                    }
                }.buttonStyle(.borderedProminent)
            }.disabled(busy)
        }.padding()
    }
}

private enum ShareImport {
    static func stage(_ providers: [NSItemProvider]) async throws {
        let fm = FileManager.default
        guard (1...256).contains(providers.count),
              let group = fm.containerURL(forSecurityApplicationGroupIdentifier: "group.dev.ghost.wozai.apple") else {
            throw CocoaError(.fileWriteNoPermission)
        }
        var folder = group.appendingPathComponent("Inbox").appendingPathComponent(UUID().uuidString)
        try fm.createDirectory(at: folder, withIntermediateDirectories: true)
        do {
            var values = URLResourceValues()
            values.isExcludedFromBackup = true
            try folder.setResourceValues(values)
            var texts = [String]()
            for (index, provider) in providers.enumerated() {
                let types = provider.registeredTypeIdentifiers.compactMap { UTType($0) }
                if !types.contains(.fileURL), types.contains(.url) {
                    let url: NSURL = try await object(provider, NSURL.self)
                    if !url.isFileURL {
                        guard let link = url.absoluteString, !link.isEmpty else { throw CocoaError(.fileReadCorruptFile) }
                        texts.append(link)
                        continue
                    }
                }
                if !types.contains(.fileURL), !types.contains(where: { $0.conforms(to: .image) }),
                   provider.canLoadObject(ofClass: NSString.self) {
                    let text: NSString = try await object(provider, NSString.self)
                    texts.append(text as String)
                    continue
                }
                let directory = folder.appendingPathComponent(String(index))
                try fm.createDirectory(at: directory, withIntermediateDirectories: false)
                if types.contains(.fileURL) {
                    let url: NSURL = try await object(provider, NSURL.self)
                    try copy(url as URL, to: directory)
                } else {
                    guard let type = types.first(where: { $0.conforms(to: .data) }) else { throw CocoaError(.fileReadUnsupportedScheme) }
                    try await withCheckedThrowingContinuation { (continuation: CheckedContinuation<Void, Error>) in
                        _ = provider.loadFileRepresentation(forTypeIdentifier: type.identifier) { url, error in
                            do {
                                guard let url else { throw error ?? CocoaError(.fileReadUnknown) }
                                try copy(url, to: directory)
                                continuation.resume()
                            } catch { continuation.resume(throwing: error) }
                        }
                    }
                }
            }
            var text = texts.joined(separator: "\n\n")
            guard text.utf8.count <= 256 * 1024 else { throw CocoaError(.fileReadTooLarge) }
            if text.utf8.count > 8192 || (!text.isEmpty && text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty) {
                let directory = folder.appendingPathComponent(String(providers.count))
                try fm.createDirectory(at: directory, withIntermediateDirectories: false)
                try Data(text.utf8).write(to: directory.appendingPathComponent("Shared.txt"))
                text = ""
            }
            if text.isEmpty, try fm.contentsOfDirectory(atPath: folder.path).isEmpty { throw CocoaError(.fileReadUnknown) }
            // Publish only once every temporary provider URL has been copied.
            try Data(text.utf8).write(to: folder.appendingPathComponent("ready"), options: .atomic)
        } catch {
            try? fm.removeItem(at: folder)
            throw error
        }
    }

    static func object<T: NSObject & NSItemProviderReading>(_ provider: NSItemProvider, _ type: T.Type) async throws -> T {
        try await withCheckedThrowingContinuation { continuation in
            _ = provider.loadObject(ofClass: type) { value, error in
                if let value = value as? T { continuation.resume(returning: value) }
                else { continuation.resume(throwing: error ?? CocoaError(.fileReadUnknown)) }
            }
        }
    }

    static func copy(_ url: URL, to directory: URL) throws {
        guard url.isFileURL else { throw CocoaError(.fileReadUnsupportedScheme) }
        let scoped = url.startAccessingSecurityScopedResource()
        defer { if scoped { url.stopAccessingSecurityScopedResource() } }
        let values = try url.resourceValues(forKeys: [.isRegularFileKey, .isSymbolicLinkKey, .fileSizeKey])
        guard values.isRegularFile == true, values.isSymbolicLink != true, let size = values.fileSize, size <= 10_737_418_240 else {
            throw CocoaError(.fileReadTooLarge)
        }
        try FileManager.default.copyItem(at: url, to: directory.appendingPathComponent(url.lastPathComponent))
    }
}
