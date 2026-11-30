import CoreGraphics
import Foundation
import ImageIO
import UniformTypeIdentifiers
import XCTest
import WozaiCore

final class ProfileAvatarTests: XCTestCase {
    func testPickedImageIsReducedAndCroppedBeforeStorage() throws {
        let folder = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString, isDirectory: true)
        try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: folder) }

        let context = try XCTUnwrap(CGContext(data: nil, width: 1024, height: 640, bitsPerComponent: 8,
                                              bytesPerRow: 0, space: CGColorSpaceCreateDeviceRGB(),
                                              bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue))
        context.setFillColor(red: 0.2, green: 0.7, blue: 0.4, alpha: 1)
        context.fill(CGRect(x: 0, y: 0, width: 1024, height: 640))
        let source = folder.appendingPathComponent("photo.png")
        let output = try XCTUnwrap(CGImageDestinationCreateWithURL(source as CFURL, UTType.png.identifier as CFString, 1, nil))
        CGImageDestinationAddImage(output, try XCTUnwrap(context.makeImage()), nil)
        XCTAssertTrue(CGImageDestinationFinalize(output))

        let data = try ProfileAvatar.thumbnail(at: source)
        let decoded = try XCTUnwrap(CGImageSourceCreateWithData(data as CFData, nil))
        let avatar = try XCTUnwrap(CGImageSourceCreateImageAtIndex(decoded, 0, nil))
        XCTAssertEqual(avatar.width, avatar.height)
        XCTAssertLessThanOrEqual(avatar.width, 512)
        XCTAssertLessThan(data.count, 1_048_576)
        XCTAssertThrowsError(try ProfileAvatar.thumbnail(at: folder.appendingPathComponent("missing.png")))
    }
}
