import CryptoKit
import CoreGraphics
import Foundation
import ImageIO

private func avatarHash(_ bytes: Data) -> String {
    bytes.isEmpty ? "" : Data(SHA256.hash(data: bytes)).hexString
}

/// Persist the exact advertised PNG so reconnects never publish different bytes at one revision.
public struct SharedAvatar: Codable, Sendable {
    let revision: UInt64
    let png: Data
    let edge: Int

    private static func file(_ directory: URL, root: Data?) -> URL {
        let key = root.map(avatarHash) ?? "local"
        return directory.appendingPathComponent("avatar-\(key).json")
    }

    static func load(_ directory: URL, root: Data? = nil) -> SharedAvatar {
        let url = file(directory, root: root)
        if let bytes = try? Data(contentsOf: url),
           let value = try? JSONDecoder().decode(Self.self, from: bytes),
           value.png.count <= 131072, (0...256).contains(value.edge) { return value }
        return Self(revision: 0, png: Data(), edge: 0)
    }

    public static func picture(in directory: URL, root: Data) -> Data? {
        let data = load(directory, root: root).png
        return data.isEmpty ? nil : data
    }

    func save(_ directory: URL, root: Data? = nil) throws {
        try JSONEncoder().encode(self).write(to: Self.file(directory, root: root), options: .atomic)
    }

    public static func publish(_ image: Data?, in directory: URL) throws {
        let revision = max(min(load(directory).revision, UInt64(Int64.max - 1)) + 1, UInt64(Date().timeIntervalSince1970 * 1000))
        guard let image else {
            try Self(revision: revision, png: Data(), edge: 0).save(directory)
            return
        }
        guard let source = CGImageSourceCreateWithData(image as CFData, nil) else { throw WozaiError.storage }
        for size in [256, 192, 128] {
            let options: [CFString: Any] = [kCGImageSourceCreateThumbnailFromImageAlways: true,
                           kCGImageSourceCreateThumbnailWithTransform: true,
                           kCGImageSourceThumbnailMaxPixelSize: size]
            let bytes = NSMutableData()
            guard let thumbnail = CGImageSourceCreateThumbnailAtIndex(source, 0, options as CFDictionary),
                  thumbnail.width == thumbnail.height,
                  let destination = CGImageDestinationCreateWithData(bytes, "public.png" as CFString, 1, nil) else { continue }
            CGImageDestinationAddImage(destination, thumbnail, nil)
            guard CGImageDestinationFinalize(destination), bytes.length <= 131072 else { continue }
            try Self(revision: revision, png: bytes as Data, edge: thumbnail.width).save(directory)
            return
        }
        throw WozaiError.storage
    }
}

private struct AvatarFrame {
    enum Kind: UInt8 { case profile, request, chunk, ack, result, cancel }
    var kind: Kind
    let revision: UInt64
    let hash: String
    var id = ""
    var offset = 0
    var code: UInt8 = 255
    var edge = 0
    var count = 0
    var bytes = Data()

    func encoded() -> NIMFrame {
        var body = WireWriter()
        body.u32(0x41563131)
        body.byte(1)
        body.byte(kind.rawValue)
        body.u64(revision)
        body.shortBytes(Data(hash.utf8))
        body.shortBytes(Data(id.utf8))
        body.u32(UInt32(offset))
        body.byte(code)
        body.byte(kind == .profile ? 1 : 0)
        if kind == .profile {
            body.shortBytes(Data((hash.isEmpty ? "" : "png").utf8))
            body.u16(edge)
            body.u16(edge)
            body.u32(UInt32(count))
        }
        body.u32(UInt32(bytes.count))
        body.data += bytes
        var output = WireWriter()
        output.u32(UInt32(body.data.count))
        output.data += body.data
        return NIMFrame(type: .avatar, binary: output.data)
    }

    static func decode(_ binary: Data) throws -> Self {
        var input = WireReader(binary)
        guard try input.u32() == binary.count - 4, try input.u32() == 0x41563131, try input.byte() == 1,
              let kind = Kind(rawValue: try input.byte()) else { throw WozaiError.protocolViolation }
        let revision = try input.u64()
        let hash = try input.text(maximum: 64, short: true)
        let id = try input.text(maximum: 36, short: true)
        let offset = Int(try input.u32())
        let code = try input.byte()
        guard revision <= UInt64(Int64.max), offset <= 131072,
              (kind == .profile && hash.isEmpty) || (hash.utf8.count == 64 && hash.utf8.allSatisfy({ (48...57).contains($0) || (97...102).contains($0) })),
              kind == .profile ? id.isEmpty : validID(id),
              kind == .ack || kind == .chunk || offset == 0,
              kind == .result ? [0,4,5,6,7].contains(code) : (kind == .cancel ? (1...3).contains(code) : code == 255),
              try input.byte() == (kind == .profile ? 1 : 0) else { throw WozaiError.protocolViolation }
        var packet = Self(kind: kind, revision: revision, hash: hash, id: id, offset: offset, code: code)
        if kind == .profile {
            let format = try input.text(maximum: 3, short: true)
            packet.edge = try input.u16()
            let height = try input.u16()
            packet.count = Int(try input.u32())
            guard height == packet.edge,
                  hash.isEmpty ? (format.isEmpty && height == 0 && packet.count == 0) :
                    (format == "png" && (1...256).contains(height) && (1...131072).contains(packet.count))
            else { throw WozaiError.protocolViolation }
        }
        let length = Int(try input.u32())
        guard kind == .chunk ? (1...4096).contains(length) : length == 0 else { throw WozaiError.protocolViolation }
        packet.bytes = try input.bytes(length)
        try input.finish()
        return packet
    }

    func matches(_ other: Self?) -> Bool {
        id == other?.id && revision == other?.revision && hash == other?.hash
    }

    func reply(_ type: Kind, offset: Int = 0, code: UInt8 = 255, bytes: Data = Data()) -> NIMFrame {
        Self(kind: type, revision: revision, hash: hash, id: id, offset: offset, code: code, bytes: bytes).encoded()
    }
}

/// Confined to the owning ChatSession. One bounded upload and download per authenticated peer.
final class AvatarExchange {
    private let directory: URL
    private let root: Data
    private var local: SharedAvatar
    private var remote: SharedAvatar
    private var download: AvatarFrame?
    private var upload: AvatarFrame?
    private var sent = 0
    private var received = Data()
    private(set) var changed = false

    init(directory: URL, root: Data) {
        self.directory = directory
        self.root = root
        local = SharedAvatar.load(directory)
        remote = SharedAvatar.load(directory, root: root)
    }

    func announce() -> [NIMFrame] {
        local = SharedAvatar.load(directory)
        var replies = [NIMFrame]()
        if let upload, upload.revision != local.revision {
            replies.append(upload.reply(.cancel, code: 2))
            self.upload = nil
        }
        replies.append(AvatarFrame(kind: .profile, revision: local.revision, hash: avatarHash(local.png),
                                   edge: local.edge, count: local.png.count).encoded())
        return replies
    }

    private func nextChunk(_ request: AvatarFrame) -> NIMFrame {
        let offset = sent
        sent = min(local.png.count, offset + 4096)
        return request.reply(.chunk, offset: offset, bytes: local.png.subdata(in: offset..<sent))
    }

    private func adopt(_ value: SharedAvatar) throws {
        try value.save(directory, root: root)
        remote = value
        changed = true
    }

    func handle(_ binary: Data) throws -> [NIMFrame] {
        changed = false
        let frame = try AvatarFrame.decode(binary)
        switch frame.kind {
        case .profile:
            guard frame.revision > remote.revision, frame.revision > (download?.revision ?? 0) else { return [] }
            var replies = [NIMFrame]()
            if let download { replies.append(download.reply(.cancel, code: 2)) }
            download = nil
            received = Data()
            if frame.hash.isEmpty {
                try adopt(SharedAvatar(revision: frame.revision, png: Data(), edge: 0))
            } else {
                var request = frame
                request.id = UUID().uuidString.lowercased()
                download = request
                replies.append(request.reply(.request))
            }
            return replies
        case .request:
            guard upload == nil else { return [frame.reply(.result, code: 4)] }
            guard frame.revision == local.revision, frame.hash == avatarHash(local.png) else {
                return [frame.reply(.cancel, code: 2)]
            }
            upload = frame
            sent = 0
            return [nextChunk(frame)]
        case .ack:
            guard frame.matches(upload), frame.offset == sent, sent < local.png.count else { return [] }
            return [nextChunk(frame)]
        case .chunk:
            guard let task = download, frame.matches(task) else { return [] }
            guard frame.offset == received.count, received.count + frame.bytes.count <= task.count else {
                throw WozaiError.protocolViolation
            }
            received += frame.bytes
            let ack = frame.reply(.ack, offset: received.count)
            guard received.count == task.count else { return [ack] }
            defer { download = nil; received = Data() }
            guard avatarHash(received) == frame.hash else { return [ack, frame.reply(.result, code: 7)] }
            guard let source = CGImageSourceCreateWithData(received as CFData, nil),
                  CGImageSourceGetType(source) as String? == "public.png", CGImageSourceGetCount(source) == 1,
                  let props = CGImageSourceCopyPropertiesAtIndex(source, 0, nil) as? [CFString: Any],
                  props[kCGImagePropertyPixelWidth] as? Int == task.edge,
                  props[kCGImagePropertyPixelHeight] as? Int == task.edge,
                  CGImageSourceCreateImageAtIndex(source, 0, [kCGImageSourceShouldCacheImmediately: true] as CFDictionary) != nil
            else { return [ack, frame.reply(.result, code: 5)] }
            do { try adopt(SharedAvatar(revision: task.revision, png: received, edge: task.edge)) }
            catch { return [ack, frame.reply(.result, code: 6)] }
            return [ack, frame.reply(.result, code: 0)]
        case .result, .cancel:
            if frame.matches(upload) { upload = nil }
            if frame.matches(download) { download = nil; received = Data() }
            return []
        }
    }
}
