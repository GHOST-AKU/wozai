import ImageIO
import SwiftUI
import UniformTypeIdentifiers

/// Serialize ImageIO work off the main actor. Picker files live only for the transfer callback.
actor MobileImages {
    static let shared = MobileImages()
    private let cache = NSCache<NSString, CGImage>()

    private init() {
        cache.totalCostLimit = 16 * 1024 * 1024
        cache.countLimit = 96
    }

    func thumbnail(at url: URL, attachment: String? = nil) -> CGImage? {
        guard !Task.isCancelled else { return nil }
        let scoped = url.startAccessingSecurityScopedResource()
        defer { if scoped { url.stopAccessingSecurityScopedResource() } }
        let edge = attachment == nil ? 160 : 1024
        guard let metadata = try? url.resourceValues(forKeys: [.fileSizeKey, .contentModificationDateKey]),
              let size = metadata.fileSize, let date = metadata.contentModificationDate else {
            return localImageThumbnail(at: url, maximumPixelSize: edge)
        }
        let key = "\(attachment ?? "review"):\(date.timeIntervalSinceReferenceDate):\(size):\(url.absoluteString)" as NSString
        if let cached = cache.object(forKey: key) { return cached }
        guard let image = localImageThumbnail(at: url, maximumPixelSize: edge), !Task.isCancelled else { return nil }
        cache.setObject(image, forKey: key, cost: image.bytesPerRow * image.height)
        return image
    }

    func avatar(at url: URL) -> CGImage? {
        guard !Task.isCancelled, let size = try? url.resourceValues(forKeys: [.fileSizeKey]).fileSize,
              size > 0, size <= 32 * 1024 * 1024 else { return nil }
        return localImageThumbnail(at: url, maximumPixelSize: 1536)
    }

    struct Preview {
        let jpeg: Data
        let image: CGImage
    }

    func render(_ source: CGImage, crop: CGRect) throws -> Preview {
        try Task.checkCancellation()
        let edge = min(512, Int(crop.width))
        let bytes = NSMutableData()
        guard edge > 0, let square = source.cropping(to: crop),
              let context = CGContext(data: nil, width: edge, height: edge, bitsPerComponent: 8, bytesPerRow: 0,
                  space: CGColorSpaceCreateDeviceRGB(), bitmapInfo: CGImageAlphaInfo.noneSkipLast.rawValue),
              let destination = CGImageDestinationCreateWithData(bytes, UTType.jpeg.identifier as CFString, 1, nil)
        else { throw CocoaError(.fileWriteUnknown) }
        let bounds = CGRect(x: 0, y: 0, width: edge, height: edge)
        context.setFillColor(gray: 1, alpha: 1)
        context.fill(bounds)
        context.interpolationQuality = .high
        context.draw(square, in: bounds)
        guard let image = context.makeImage() else { throw CocoaError(.fileWriteUnknown) }
        CGImageDestinationAddImage(destination, image, [kCGImageDestinationLossyCompressionQuality: 0.88] as CFDictionary)
        guard CGImageDestinationFinalize(destination), bytes.length <= 1_048_576,
              let encoded = CGImageSourceCreateWithData(bytes as Data as CFData, nil),
              let decoded = CGImageSourceCreateImageAtIndex(encoded, 0, nil)
        else { throw CocoaError(.fileWriteUnknown) }
        return Preview(jpeg: bytes as Data, image: decoded)
    }
}

struct ReviewThumbnail: View {
    let url: URL
    @State private var thumbnail: CGImage?

    var body: some View {
        Group {
            if let thumbnail {
                Image(decorative: thumbnail, scale: 1).resizable().scaledToFill()
            } else {
                Image(systemName: "photo").foregroundStyle(.secondary)
            }
        }
        .frame(width: 38, height: 38)
        .clipShape(RoundedRectangle(cornerRadius: 7, style: .continuous))
        .accessibilityHidden(true)
        .task(id: url) {
            thumbnail = nil
            let image = await MobileImages.shared.thumbnail(at: url)
            if !Task.isCancelled { thumbnail = image }
        }
    }
}

@MainActor
struct AvatarEditor: View {
    @Environment(\.dismiss) private var dismiss
    let source: CGImage
    let save: (Data) throws -> Void
    @State private var center: CGPoint?
    @State private var zoom: CGFloat = 1
    @GestureState private var movement: CGSize = .zero
    @GestureState private var magnification: CGFloat = 1
    @State private var preview: MobileImages.Preview?
    @State private var rendering = false
    @State private var failed = false

    // Keep the crop in oriented source pixels across iPad resizing and device rotation.
    private func crop(at scale: CGFloat, shift: CGSize = .zero, viewport: CGFloat = 1) -> CGRect {
        let width = CGFloat(source.width), height = CGFloat(source.height)
        let side = max(1, (min(width, height) / min(8, max(1, scale))).rounded())
        let anchor = center ?? CGPoint(x: width / 2, y: height / 2)
        let factor = side / max(1, viewport)
        let x = (anchor.x - shift.width * factor - side / 2).rounded()
        let y = (anchor.y - shift.height * factor - side / 2).rounded()
        return CGRect(x: min(width - side, max(0, x)), y: min(height - side, max(0, y)), width: side, height: side)
    }

    var body: some View {
        NavigationStack {
            VStack(spacing: 16) {
                if let preview {
                    Spacer()
                    Image(decorative: preview.image, scale: 1).resizable().scaledToFit()
                        .frame(maxWidth: 260, maxHeight: 260).clipShape(Circle())
                        .accessibilityLabel("Avatar preview")
                    Text("Saved on this device").font(.footnote).foregroundStyle(.secondary)
                    Spacer()
                } else {
                    GeometryReader { proxy in
                        let side = min(proxy.size.width, proxy.size.height, 480)
                        canvas(side: side).frame(maxWidth: .infinity, maxHeight: .infinity)
                    }
                    #if os(macOS)
                    Text("Drag to move. Pinch or use the slider to zoom.").font(.subheadline).foregroundStyle(.secondary)
                    #else
                    Text("Move and pinch to adjust").font(.subheadline).foregroundStyle(.secondary)
                    #endif
                    HStack {
                        Image(systemName: "minus.magnifyingglass")
                        Slider(value: $zoom, in: 1...8).accessibilityLabel("Zoom")
                        Image(systemName: "plus.magnifyingglass")
                    }.frame(maxWidth: 420)
                    Button("Reset", systemImage: "arrow.counterclockwise") { center = nil; zoom = 1 }
                }
            }
            .padding()
            .disabled(rendering)
            .overlay { if rendering { ProgressView().padding().background(.regularMaterial, in: Circle()) } }
            .navigationTitle(preview == nil ? Text("Change avatar") : Text("Avatar preview"))
            #if os(iOS)
            .navigationBarTitleDisplayMode(.inline)
            #endif
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    if preview != nil {
                        Button("Adjust") { preview = nil }
                    } else {
                        Button("Cancel") { dismiss() }
                    }
                }
                ToolbarItem(placement: .confirmationAction) {
                    if let preview {
                        Button("Save") {
                            do { try save(preview.jpeg); dismiss() }
                            catch { failed = true }
                        }
                    } else {
                        Button("Preview") { prepare() }.disabled(rendering)
                    }
                }
            }
            .alert("Could not update the avatar.", isPresented: $failed) {
                Button("OK", role: .cancel) {}
            }
        }
    }

    private func canvas(side: CGFloat) -> some View {
        let rect = crop(at: zoom * magnification, shift: movement, viewport: side)
        let ratio = side / rect.width
        return ZStack(alignment: .topLeading) {
            Image(decorative: source, scale: 1).resizable()
                .frame(width: CGFloat(source.width) * ratio, height: CGFloat(source.height) * ratio)
                .offset(x: -rect.minX * ratio, y: -rect.minY * ratio)
        }
        .frame(width: side, height: side, alignment: .topLeading)
        .clipped()
        .overlay {
            Path { path in
                let bounds = CGRect(x: 0, y: 0, width: side, height: side)
                path.addRect(bounds)
                path.addEllipse(in: bounds)
            }.fill(.black.opacity(0.54), style: FillStyle(eoFill: true))
            Circle().strokeBorder(.white.opacity(0.85), lineWidth: 1)
        }
        .contentShape(Rectangle())
        .gesture(DragGesture().updating($movement) { value, shift, _ in shift = value.translation }
            .onEnded { value in
                let frame = crop(at: zoom, shift: value.translation, viewport: side)
                center = CGPoint(x: frame.midX, y: frame.midY)
            })
        .simultaneousGesture(MagnifyGesture().updating($magnification) { value, factor, _ in
            factor = value.magnification
        }.onEnded { zoom = max(1, min(8, zoom * $0.magnification)) })
        .accessibilityElement()
        .accessibilityLabel("Move and pinch to adjust")
        .accessibilityAdjustableAction { direction in
            zoom = min(8, max(1, zoom + (direction == .increment ? 0.5 : -0.5)))
        }
    }

    private func prepare() {
        let rect = crop(at: zoom)
        rendering = true
        Task {
            defer { rendering = false }
            do { preview = try await MobileImages.shared.render(source, crop: rect) }
            catch { failed = true }
        }
    }
}
