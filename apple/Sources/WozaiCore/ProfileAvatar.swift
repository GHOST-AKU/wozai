import CoreGraphics
import Foundation
import ImageIO
import UniformTypeIdentifiers

public func localImageThumbnail(at url: URL, maximumPixelSize: Int) -> CGImage? {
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

public enum ProfileAvatar {
    public static func thumbnail(at url: URL) throws -> Data {
        guard let image = localImageThumbnail(at: url, maximumPixelSize: 512) else {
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
        return data as Data
    }

    private static func file(createDirectory: Bool = false) throws -> URL {
        let directory = try FileManager.default.url(for: .applicationSupportDirectory, in: .userDomainMask,
                                                     appropriateFor: nil, create: createDirectory)
            .appendingPathComponent("NearbyIM", isDirectory: true)
        if createDirectory { try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true) }
        return directory.appendingPathComponent("profile-avatar.jpg")
    }

    public static func load() -> Data? {
        guard let url = try? file(), let size = try? url.resourceValues(forKeys: [.fileSizeKey]).fileSize,
              size > 0, size <= 1_048_576 else { return nil }
        return try? Data(contentsOf: url)
    }

    public static func save(_ data: Data) throws { try data.write(to: file(createDirectory: true), options: .atomic) }

    public static func remove() throws {
        do { try FileManager.default.removeItem(at: file()) }
        catch let error as CocoaError where error.code == .fileNoSuchFile {}
    }
}

