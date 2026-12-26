import ImageIO
import PhotosUI
import QuickLook
import SwiftUI
import UniformTypeIdentifiers
import WozaiCore
#if os(macOS)
import AppKit
#else
import UIKit
#endif

@MainActor
struct AttachmentControls: View {
    @Environment(AppModel.self) private var model
    let peerID: String
    @State private var choosingFiles = false
    @State private var choosingPhotos = false
    @State private var photos: [PhotosPickerItem] = []
    @State private var selectionGeneration: UUID?
    @State private var review: AttachmentReview?
    @State private var importing = false

    var body: some View {
        Menu {
            Button("Choose files", systemImage: "folder") {
                selectionGeneration = model.verificationGeneration
                choosingFiles = true
            }
            Button("Photos and videos", systemImage: "photo.on.rectangle") {
                selectionGeneration = model.verificationGeneration
                choosingPhotos = true
            }
        } label: {
            Label("Attach", systemImage: "plus.circle").labelStyle(.iconOnly).font(.title3)
                .frame(width: 44, height: 44).contentShape(Rectangle())
        }
        .disabled(importing || model.connectionState != .connected || model.activePeer?.id != peerID)
        .sheet(item: $review) { selection in
            AttachmentReviewPage(selection: selection, peerID: peerID)
        }
        .fileImporter(isPresented: $choosingFiles, allowedContentTypes: [.item], allowsMultipleSelection: true) { result in
            guard let generation = selectionGeneration else { return }
            selectionGeneration = nil
            switch result {
            case .success(let urls):
                if !urls.isEmpty { review = AttachmentReview(urls: urls, generation: generation, importedPhotos: false) }
            case .failure(let error) where (error as NSError).code != NSUserCancelledError: model.fileError(error)
            default: break
            }
        }
        .photosPicker(isPresented: $choosingPhotos, selection: $photos, maxSelectionCount: 256,
                      matching: .any(of: [.images, .videos]), preferredItemEncoding: .current)
        .onChange(of: photos) { _, selected in
            guard !selected.isEmpty, let generation = selectionGeneration else { return }
            photos = []
            selectionGeneration = nil
            importing = true
            Task {
                defer { importing = false }
                var urls: [URL] = []
                do {
                    for photo in selected {
                        guard let imported = try await photo.loadTransferable(type: ImportedMedia.self) else {
                            throw CocoaError(.fileReadUnknown)
                        }
                        urls.append(imported.url)
                    }
                    review = AttachmentReview(urls: urls, generation: generation, importedPhotos: true)
                } catch {
                    ImportedMedia.discard(urls)
                    model.fileError(error)
                }
            }
        }
    }
}

private struct AttachmentReview: Identifiable {
    let id = UUID()
    let urls: [URL]
    let generation: UUID
    let importedPhotos: Bool
}

@MainActor
private struct AttachmentReviewPage: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    let selection: AttachmentReview
    let peerID: String
    @State private var submitted = false
    private var canSend: Bool {
        model.verificationGeneration == selection.generation &&
        model.connectionState == .connected && model.activePeer?.id == peerID
    }

    var body: some View {
        NavigationStack {
            List {
                if !canSend { Label("Not connected", systemImage: "wifi.slash").foregroundStyle(.secondary) }
                ForEach(Array(selection.urls.enumerated()), id: \.offset) { _, url in
                    Label {
                        Text(verbatim: url.lastPathComponent)
                    } icon: {
                        let type = UTType(filenameExtension: url.pathExtension)
                        #if os(iOS)
                        if type?.conforms(to: .image) == true {
                            ReviewThumbnail(url: url)
                        } else {
                            Image(systemName: "doc")
                        }
                        #else
                        Image(systemName: type?.conforms(to: .image) == true ? "photo" : "doc")
                        #endif
                    }
                }
            }
            .navigationTitle("Review attachments")
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    Button("Send") {
                        guard canSend else { return }
                        submitted = true
                        model.sendFiles(selection.urls, peerID: peerID, generation: selection.generation)
                        dismiss()
                    }.disabled(!canSend || submitted)
                }
            }
        }
        .onDisappear {
            if selection.importedPhotos && !submitted { ImportedMedia.discard(selection.urls) }
        }
        #if os(macOS)
        .frame(minWidth: 440, minHeight: 360)
        #endif
    }
}

private struct ImportedMedia: Transferable {
    let url: URL
    static var transferRepresentation: some TransferRepresentation {
        FileRepresentation(importedContentType: .item) { incoming in
            let folder = FileManager.default.urls(for: .documentDirectory, in: .userDomainMask)[0]
                .appendingPathComponent("Selected media", isDirectory: true)
                .appendingPathComponent(UUID().uuidString, isDirectory: true)
            try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
            let destination = folder.appendingPathComponent(incoming.file.lastPathComponent)
            do {
                // Keep the original name and bytes in a per-selection directory.
                try FileManager.default.copyItem(at: incoming.file, to: destination)
                return ImportedMedia(url: destination)
            } catch {
                try? FileManager.default.removeItem(at: folder)
                throw error
            }
        }
    }

    static func discard(_ urls: [URL]) {
        Task.detached(priority: .utility) {
            for url in urls { try? FileManager.default.removeItem(at: url.deletingLastPathComponent()) }
        }
    }
}

func localImageThumbnail(at url: URL, maximumPixelSize: Int) -> CGImage? {
    guard let source = CGImageSourceCreateWithURL(url as CFURL, [kCGImageSourceShouldCache: false] as CFDictionary),
          let properties = CGImageSourceCopyPropertiesAtIndex(source, 0, nil) as? [CFString: Any],
          let width = properties[kCGImagePropertyPixelWidth] as? Int,
          let height = properties[kCGImagePropertyPixelHeight] as? Int,
          width > 0, height > 0, width <= 32768, height <= 32768,
          Int64(width) * Int64(height) <= 100_000_000 else { return nil }
    return CGImageSourceCreateThumbnailAtIndex(source, 0, [
        kCGImageSourceCreateThumbnailFromImageAlways: true,
        kCGImageSourceCreateThumbnailWithTransform: true,
        kCGImageSourceThumbnailMaxPixelSize: maximumPixelSize
    ] as CFDictionary)
}

@MainActor
struct AttachmentBubble: View {
    @Environment(AppModel.self) private var model
    let record: AttachmentRecord
    var previewWillAppear: () -> Void = {}
    var visibilityChanged: (Bool) -> Void = { _ in }
    @State private var photoVisible = false
    @State private var photoRead = false
    @Environment(\.wozaiAccent) private var accent
    #if os(iOS)
    @Environment(\.palette) private var palette
    #endif
    @State private var preview: URL?
    @State private var image: CGImage?
    @State private var details = false
    private var complete: Bool { ["received", "saved"].contains(record.state) }
    private var file: URL { record.outgoing ? record.path : record.destination }
    private var isImage: Bool { record.info.isPreviewableImage }
    private var visibleToRead: Bool { photoVisible && !record.outgoing && image != nil && preview == nil && !details }
    private var time: Date { Date(timeIntervalSince1970: Double(record.info.time) / 1000) }
    private var size: String { ByteCountFormatter.string(fromByteCount: Int64(record.info.size), countStyle: .file) }
    private var status: String {
        switch record.state {
        case "queued": return String(localized: "Queued")
        case "offered": return String(localized: "Waiting for acceptance")
        case "paused": return String(localized: "Paused")
        case "saved", "received": return record.outgoing ? String(localized: "Saved on other device") : String(localized: "Saved")
        case "canceled": return String(localized: "Canceled")
        case "failed": return String(localized: "Failed")
        case "awaiting_saved": return String(localized: "Waiting for saved receipt")
        default: return String(localized: "Transferring")
        }
    }
    var body: some View {
        HStack {
            if record.outgoing { Spacer(minLength: 40) }
            card
            if !record.outgoing { Spacer(minLength: 40) }
        }
    }

    private var card: some View {
        VStack(alignment: .leading, spacing: 8) {
            if let image {
                photoBubble(image)
            } else {
                #if os(iOS)
                Label {
                    Text(verbatim: record.info.name).font(.headline).lineLimit(2)
                } icon: {
                    Image(systemName: isImage ? "photo" : "doc.fill").foregroundStyle(palette.ink)
                        .frame(width: 36, height: 36).background(palette.fill, in: RoundedRectangle(cornerRadius: 10))
                }
                #else
                Label { Text(verbatim: record.info.name).lineLimit(2) } icon: { Image(systemName: isImage ? "photo" : "doc") }
                #endif
                ViewThatFits(in: .horizontal) {
                    HStack { Text(status); Text(size) }
                    VStack(alignment: .leading) { Text(status); Text(size) }
                }.font(.caption).foregroundStyle(.secondary)
                if !complete && !["canceled", "failed"].contains(record.state) {
                    ProgressView(value: Double(record.offset), total: Double(max(1, record.info.size)))
                        #if os(iOS)
                        .tint(palette.fill)
                        #endif
                    Text("\(ByteCountFormatter.string(fromByteCount: Int64(record.offset), countStyle: .file)) / \(ByteCountFormatter.string(fromByteCount: Int64(record.info.size), countStyle: .file))").font(.caption.monospacedDigit())
                }
                HStack {
                    if complete {
                        Button("Open") { model.accessFile(file); preview = file }
                        #if os(macOS)
                        Button("Show in Finder") { model.accessFile(file); NSWorkspace.shared.activateFileViewerSelecting([file]) }
                        #endif
                    } else if model.connectionState == .connected, model.activePeer?.id == record.peerID,
                              model.activePeer?.root == record.root {
                        if record.state == "paused" { Button("Resume") { model.fileControl(record.id, resume: true) } }
                        else if !["canceled", "failed"].contains(record.state) {
                            Button("Pause") { model.fileControl(record.id) }.disabled(record.state == "offered")
                        }
                        if !["canceled", "failed"].contains(record.state) { Button("Cancel", role: .destructive) { model.fileControl(record.id, cancel: true) } }
                    }
                    Menu {
                        Button("Transfer details", systemImage: "info.circle") { details = true }
                        if complete { ShareLink(item: file) { Label("Share", systemImage: "square.and.arrow.up") } }
                    } label: { Label("File options", systemImage: "ellipsis.circle").labelStyle(.iconOnly) }
                }.buttonStyle(.borderless)
            }
        }
        .padding(image == nil ? 12 : 0)
        .background {
            #if os(iOS)
            if image == nil {
                RoundedRectangle(cornerRadius: 18, style: .continuous).fill(palette.received)
                    .overlay {
                        if record.outgoing {
                            RoundedRectangle(cornerRadius: 18).strokeBorder(palette.fill, lineWidth: 1.5)
                        }
                    }
            }
            #else
            if image == nil { RoundedRectangle(cornerRadius: 12).fill(.quaternary) }
            #endif
        }
        .frame(maxWidth: 420, alignment: record.outgoing ? .trailing : .leading)
        .onChange(of: visibleToRead, initial: true) { _, visible in visibilityChanged(visible) }
        .onDisappear { visibilityChanged(false) }
        .task(id: complete && isImage ? model.revision[record.peerID, default: 0] : nil) {
            if record.outgoing, complete, isImage { photoRead = await model.isPhotoRead(record) }
        }
        .quickLookPreview($preview)
        .sheet(isPresented: $details) {
            NavigationStack {
                Form {
                    LabeledContent("File") { Text(verbatim: record.info.name) }
                    LabeledContent("Status", value: status)
                    LabeledContent("Size", value: size)
                    LocalPathLabel(path: model.path(for: record))
                }
                .navigationTitle("Transfer details")
                .toolbar { ToolbarItem(placement: .confirmationAction) { Button("Done") { details = false } } }
            }
        }
        .task(id: complete ? file : nil) {
            image = nil
            guard complete, isImage else { return }
            let sourceURL = file
            model.accessFile(sourceURL)
            #if os(iOS)
            let thumbnail = await MobileImages.shared.thumbnail(at: sourceURL, attachment: record.key)
            #else
            let thumbnail = await Task.detached(priority: .utility) {
                localImageThumbnail(at: sourceURL, maximumPixelSize: 1024)
            }.value
            #endif
            if !Task.isCancelled, let thumbnail {
                previewWillAppear()
                image = thumbnail
            }
        }
    }
    private func photoBubble(_ image: CGImage) -> some View {
        Button { model.accessFile(file); preview = file } label: {
            Image(decorative: image, scale: 1).resizable().scaledToFit()
                .frame(maxWidth: 360, maxHeight: 330)
                .overlay(alignment: .bottomTrailing) {
                    HStack(spacing: 5) {
                        Text(time, format: .dateTime.hour().minute())
                        if record.outgoing {
                            Image(systemName: photoRead ? "checkmark.circle.fill" : "checkmark.circle")
                                .foregroundStyle(photoRead ? accent : Color.white)
                                .accessibilityLabel(photoRead ? Text("Read") : Text("Saved on other device"))
                        }
                    }
                    .font(.caption2.monospacedDigit()).foregroundStyle(.white)
                    .padding(.horizontal, 8).padding(.vertical, 4)
                    .background(.black.opacity(0.72), in: Capsule()).padding(6)
                }
                .clipShape(RoundedRectangle(cornerRadius: 14))
        }
        .buttonStyle(.plain)
        .accessibilityLabel(Text(verbatim: record.info.name))
        .accessibilityHint("Open original image")
        .accessibilityIdentifier("imageAttachmentPreview")
        .onGeometryChange(for: Bool.self) { geometry in
            let frame = geometry.frame(in: .scrollView)
            let height = geometry.bounds(of: .scrollView)?.height ?? 0
            return !record.outgoing && ReadVisibility.visible(top: Double(frame.minY), height: Double(frame.height), viewportHeight: Double(height))
        } action: { photoVisible = $0 }
        .contextMenu {
            Button("Open", systemImage: "photo") { model.accessFile(file); preview = file }
            ShareLink(item: file) { Label("Share", systemImage: "square.and.arrow.up") }
            Button("Transfer details", systemImage: "info.circle") { details = true }
        }
    }
}

@MainActor
struct ReceiveFolderSettings: View {
    @Environment(AppModel.self) private var model
    @State private var selecting = false
    var body: some View {
        Section("Files") {
            #if os(iOS)
            Button { selecting = true } label: {
                Label { Text("Choose receive folder") } icon: { SettingGlyph(symbol: "folder") }
            }.disabled(model.busy)
            #else
            Button("Choose receive folder", systemImage: "folder") { selecting = true }
                .disabled(model.busy)
            #endif
            Text(model.receiveFolderName).font(.caption).foregroundStyle(.secondary)
        }
        .fileImporter(isPresented: $selecting, allowedContentTypes: [.folder]) { result in
            switch result {
            case .success(let url): model.chooseReceiveFolder(url)
            case .failure(let error): model.fileError(error)
            }
        }
    }
}
