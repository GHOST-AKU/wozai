import ImageIO
import SwiftUI
import UniformTypeIdentifiers
import WozaiCore
#if os(iOS)
import PhotosUI
#endif

struct VerificationPNG: FileDocument {
    static var readableContentTypes: [UTType] { [.png] }
    let data: Data
    init(_ data: Data) { self.data = data }
    init(configuration: ReadConfiguration) throws {
        guard let data = configuration.file.regularFileContents else { throw WozaiError.storage }
        self.data = data
    }
    func fileWrapper(configuration: WriteConfiguration) throws -> FileWrapper { FileWrapper(regularFileWithContents: data) }
}

@MainActor
struct VerificationQRControls: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    let peer: VerifiedPeer
    let generation: UUID
    @State private var png = Data()
    @State private var image: CGImage?
    @State private var exporting = false
    @State private var choosing = false
    @State private var reading = false
    @State private var matched: Bool?
    #if os(iOS)
    @State private var camera = false
    @State private var photo: PhotosPickerItem?
    #endif
    private var current: Bool { model.activePeer == peer && model.verificationGeneration == generation && model.connectionState == .connected }

    var body: some View {
        Section("Verification QR code") {
            if let image {
                Image(decorative: image, scale: 1).interpolation(.none).resizable().scaledToFit()
                    .frame(maxWidth: 280, maxHeight: 280).background(.white)
                    .accessibilityLabel("Full identity safety code QR")
            }
            Button("Save QR image", systemImage: "square.and.arrow.down") { exporting = true }.disabled(png.isEmpty)
            Button("Read QR image", systemImage: "photo") { choosing = true }.disabled(reading || !current)
            #if os(iOS)
            PhotosPicker(selection: $photo, matching: .images) {
                Label("Choose from Photos", systemImage: "photo.on.rectangle")
            }.disabled(reading || !current)
            Button("Scan QR code", systemImage: "qrcode.viewfinder") {
                matched = nil
                camera = true
            }.disabled(reading || !current)
            #endif
            if reading { ProgressView() }
            if let matched {
                Label(matched ? LocalizedStringKey("Scanned codes match") : LocalizedStringKey("The scanned code does not match"), systemImage: matched ? "checkmark.shield" : "exclamationmark.shield")
                if matched {
                    Button("Verify scanned code") { Task { await model.verify(peer, generation: generation); dismiss() } }.disabled(!current)
                }
            }
        }
        .task(id: generation) {
            guard let identity = model.identity else { return }
            do {
                let data = try await Task.detached { try VerificationQR.png(local: identity.root, remote: peer.root) }.value
                guard !Task.isCancelled else { return }
                png = data
                if let source = CGImageSourceCreateWithData(data as CFData, nil) { image = CGImageSourceCreateImageAtIndex(source, 0, nil) }
            } catch { model.show(error) }
        }
        .fileExporter(isPresented: $exporting, document: VerificationPNG(png), contentType: .png, defaultFilename: "NearbyIM-identity-verification") { result in
            if case .failure(let error) = result { model.show(error) }
        }
        .fileImporter(isPresented: $choosing, allowedContentTypes: [.image]) { result in
            switch result {
            case .failure(let error): model.show(error)
            case .success(let url):
                reading = true; matched = nil
                Task {
                    let access = url.startAccessingSecurityScopedResource()
                    defer { if access { url.stopAccessingSecurityScopedResource() }; reading = false }
                    do { check(try await Task.detached { try VerificationQR.read(url) }.value) }
                    catch { model.show(error) }
                }
            }
        }
        #if os(iOS)
        .sheet(isPresented: $camera) {
            MobileQRScanner(photo: $photo) { codes in
                guard camera, current, photo == nil else { return }
                camera = false
                check(codes)
            }
        }
        .onChange(of: current) { _, active in
            if !active { camera = false; matched = nil; photo = nil }
        }
        .task(id: photo) {
            guard let selection = photo else { return }
            camera = false
            matched = nil
            reading = true
            defer {
                if photo == selection { photo = nil }
                reading = false
            }
            do {
                let image = try await selection.loadTransferable(type: VerificationImage.self)
                guard !Task.isCancelled, current else { return }
                check(image?.codes ?? [])
            } catch {
                if !Task.isCancelled { model.show(error) }
            }
        }
        #endif
    }
    private func check(_ values: [String]) {
        guard current, let identity = model.identity else { matched = false; return }
        matched = values.count == 1 && (try? VerificationQR.matches(values[0], local: identity.root, remote: peer.root)) == true
    }
}

#if os(iOS)
private struct VerificationImage: Transferable {
    let codes: [String]

    static var transferRepresentation: some TransferRepresentation {
        FileRepresentation(importedContentType: .image) { file in
            let url = file.file
            let codes = try await Task.detached(priority: .userInitiated) {
                try VerificationQR.read(url)
            }.value
            return VerificationImage(codes: codes)
        }
    }
}
#endif
