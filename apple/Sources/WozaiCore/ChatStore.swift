import Foundation
import SQLite3

public enum MessageStatus: String, Codable, Sendable { case pending, sent, delivered, read, unconfirmed }

public struct MessageCursor: Equatable, Sendable {
    public let sequence: Int64
}

public struct ChatMessage: Identifiable, Equatable, Sendable {
    public let id: String
    public let peerID: String
    public let body: String
    public let timestamp: UInt64
    public let outgoing: Bool
    public let status: MessageStatus
    public let cursor: MessageCursor
    public var replyRow = ""
    public var edited = false
    public var recalled = false
    public var queued = false
    public var mine = ""
    public var theirs = ""
    public var rowID: String { (outgoing ? "out-" : "in-") + id }
}

public struct MessagePage: Sendable {
    public let messages: [ChatMessage]
    public let hasEarlier: Bool
    public init(messages: [ChatMessage], hasEarlier: Bool) {
        self.messages = messages; self.hasEarlier = hasEarlier
    }
}

public struct Conversation: Identifiable, Equatable, Sendable {
    public let id: String
    public let nickname: String
    public let root: Data
    public let remembered: Bool
    public let verified: Bool
    public let lastActivity: UInt64
    public let preview: String?
}

/// SQLite FULL commits precede incoming ACKs; no full-history snapshots are rewritten.
public struct HistoryMatch: Identifiable, Sendable {
    public let id: Int64
    public let peerID: String
    public let row: String
    public let snippet: String
}

public actor ChatStore {
    private var livePeers = Set<String>()
    func claim(_ id: String) -> Bool { livePeers.count < 4 && livePeers.insert(id).inserted }
    func release(_ id: String) { livePeers.remove(id) }
    private let database: SQLiteDatabase
    public nonisolated let directory: URL

    public init(url: URL) throws {
        self.directory = url.deletingLastPathComponent()
        var directory = self.directory
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        // Exclude the directory before SQLite can create the database or WAL sidecars.
        var values = URLResourceValues()
        values.isExcludedFromBackup = true
        try directory.setResourceValues(values)
        database = try SQLiteDatabase(url: url)
        try database.run("PRAGMA journal_mode=WAL")
        try database.run("PRAGMA synchronous=FULL")
        try database.run("PRAGMA cache_size=-1024")
        try database.run("CREATE TABLE IF NOT EXISTS contacts (id TEXT PRIMARY KEY, nickname TEXT NOT NULL, root BLOB NOT NULL, local_root BLOB NOT NULL, trusted INTEGER NOT NULL, verified INTEGER NOT NULL DEFAULT 0, activity INTEGER NOT NULL DEFAULT 0)")
        try database.run("CREATE TABLE IF NOT EXISTS messages (peer TEXT NOT NULL, id TEXT NOT NULL, outgoing INTEGER NOT NULL, body TEXT NOT NULL, time INTEGER NOT NULL, status TEXT NOT NULL, PRIMARY KEY(peer,id,outgoing))")
        if try !database.rows("PRAGMA table_info(messages)").contains(where: { $0["name"]?.text == "deleted" }) {
            try database.run("ALTER TABLE messages ADD COLUMN deleted INTEGER NOT NULL DEFAULT 0")
        }
        // SQLite indexes include rowid, so peer + local insertion order needs no timestamp index.
        try database.run("CREATE INDEX IF NOT EXISTS message_receipt_order ON messages(peer)")
        try database.run("DROP INDEX IF EXISTS message_order")
        let columns = try database.rows("PRAGMA table_info(messages)").map { $0["name"]?.text }
        for name in ["replyRow", "mine", "theirs", "reactionID", "reactionRoot", "queuedID", "queuedRoot"] where !columns.contains(name) {
            try database.run("ALTER TABLE messages ADD COLUMN \(name) TEXT NOT NULL DEFAULT ''")
        }
        for name in ["myRevision", "theirRevision", "revision", "recalled"] where !columns.contains(name) {
            try database.run("ALTER TABLE messages ADD COLUMN \(name) INTEGER NOT NULL DEFAULT 0")
        }
        try database.run("CREATE INDEX IF NOT EXISTS reaction_queue ON messages(peer,reactionID) WHERE reactionID<>''")
        try database.run("CREATE TABLE IF NOT EXISTS hidden_files (key TEXT PRIMARY KEY)")
        try database.run("CREATE TABLE IF NOT EXISTS local_reads (peer TEXT NOT NULL,id TEXT NOT NULL,state TEXT NOT NULL,PRIMARY KEY(peer,id))")
        try database.run("CREATE TABLE IF NOT EXISTS photo_receipts (peer TEXT NOT NULL,root BLOB NOT NULL,id TEXT NOT NULL,outgoing INTEGER NOT NULL,read INTEGER NOT NULL DEFAULT 0,PRIMARY KEY(peer,root,id,outgoing))")
        try database.run("CREATE TABLE IF NOT EXISTS preferences (key TEXT PRIMARY KEY,value TEXT NOT NULL)")
        try database.run("CREATE TABLE IF NOT EXISTS drafts (peer TEXT PRIMARY KEY, body TEXT NOT NULL)")
        try database.run("UPDATE messages SET status='unconfirmed' WHERE outgoing=1 AND status IN ('pending','sent')")
    }

    public func recordPeer(_ peer: VerifiedPeer, remember: Bool, localRoot: Data) throws {
        _ = try canonicalRoot(peer.root)
        if let pinned = try trustedRoot(peerID: peer.id), pinned != peer.root { throw WozaiError.identityChanged }
        try database.run("DELETE FROM local_reads WHERE peer=? AND EXISTS (SELECT 1 FROM contacts WHERE id=? AND root!=?)",
                         [.text(peer.id), .text(peer.id), .blob(peer.root)])
        try database.run("""
            INSERT INTO contacts(id,nickname,root,local_root,trusted,activity) VALUES(?,?,?,?,?,?)
            ON CONFLICT(id) DO UPDATE SET nickname=excluded.nickname,
            verified=CASE WHEN contacts.root=excluded.root AND contacts.local_root=excluded.local_root THEN contacts.verified ELSE 0 END,
            root=excluded.root,local_root=excluded.local_root,trusted=MAX(contacts.trusted,excluded.trusted),activity=excluded.activity
            """, [.text(peer.id), .text(peer.nickname), .blob(peer.root), .blob(localRoot), .integer(remember ? 1 : 0), .integer(Int64(Date().timeIntervalSince1970 * 1000))])
    }

    public func remember(_ peer: VerifiedPeer, localRoot: Data) throws { try recordPeer(peer, remember: true, localRoot: localRoot) }

    public func trustedRoot(peerID: String) throws -> Data? {
        try database.rows("SELECT root FROM contacts WHERE id=? AND trusted=1", [.text(peerID)]).first?["root"]?.blob
    }

    public func forget(peerID: String) throws {
        try database.run("UPDATE messages SET queuedID='',queuedRoot='',reactionID='',reactionRoot='' WHERE peer=?", [.text(peerID)])
        try database.run("UPDATE contacts SET trusted=0,verified=0 WHERE id=?", [.text(peerID)])
    }

    public func markVerified(_ peer: VerifiedPeer, localRoot: Data) throws {
        try database.run("UPDATE contacts SET verified=1 WHERE id=? AND root=? AND local_root=?", [.text(peer.id), .blob(peer.root), .blob(localRoot)])
    }

    public func conversations(localRoot: Data) throws -> [Conversation] {
        try database.rows("""
            SELECT contacts.*, (SELECT substr(body, 1, 160) FROM messages
                WHERE peer = contacts.id AND deleted=0 ORDER BY rowid DESC LIMIT 1) AS preview
            FROM contacts ORDER BY activity DESC LIMIT 500
            """).map { row in
            Conversation(id: row["id"]!.text, nickname: row["nickname"]!.text, root: row["root"]!.blob,
                         remembered: row["trusted"]!.integer == 1,
                         verified: row["verified"]!.integer == 1 && row["local_root"]!.blob == localRoot,
                         lastActivity: UInt64(max(0, row["activity"]!.integer)),
                         preview: row["preview"]?.text)
        }
    }

    @discardableResult
    public func saveIncoming(peerID: String, frame: NIMFrame, replyRow: String = "") throws -> Bool {
        guard frame.type == .text else { throw WozaiError.protocolViolation }
        _ = try frame.encoded(textLimit: TextLimits.extended)
        let prior = try database.rows("SELECT body,time,deleted,replyRow FROM messages WHERE peer=? AND id=? AND outgoing=0", [.text(peerID), .text(frame.id)])
        if let row = prior.first {
            if row["deleted"]?.integer == 1 { return false }
            guard row["replyRow"]!.text == replyRow, row["body"]!.text == frame.body, row["time"]!.integer == Int64(frame.timestamp) else { throw WozaiError.protocolViolation }
            return false
        }
        try insert(peerID: peerID, frame: frame, replyRow: replyRow, outgoing: false, status: .delivered)
        return true
    }

    public func saveOutgoing(peerID: String, frame: NIMFrame, replyRow: String = "", root: Data? = nil) throws {
        _ = try frame.encoded(textLimit: TextLimits.extended)
        try insert(peerID: peerID, frame: frame, replyRow: replyRow, outgoing: true, status: .pending, root: root)
    }

    private func insert(peerID: String, frame: NIMFrame, replyRow: String, outgoing: Bool, status: MessageStatus, root: Data? = nil) throws {
        try database.run("INSERT INTO messages(peer,id,outgoing,body,time,status,replyRow,queuedID,queuedRoot) VALUES(?,?,?,?,?,?,?,?,?)",
                         [.text(peerID), .text(frame.id), .integer(outgoing ? 1 : 0), .text(frame.body), .integer(Int64(frame.timestamp)),  .text(status.rawValue), .text(replyRow),
                          .text(root == nil ? "" : frame.id), .text(root?.base64EncodedString() ?? "")])
        try database.run("UPDATE contacts SET activity=? WHERE id=?", [.integer(Int64(Date().timeIntervalSince1970 * 1000)), .text(peerID)])
    }

    public func queueOffline(_ contact: Conversation, body: String, replyRow: String) throws {
        guard try trustedRoot(peerID: contact.id) == contact.root, TextLimits.canSend(body, limit: TextLimits.legacy)
        else { throw WozaiError.identityChanged }
        let frame = NIMFrame(type: .text, id: UUID().uuidString.lowercased(), body: body,
                             timestamp: UInt64(Date().timeIntervalSince1970 * 1000))
        try saveOutgoing(peerID: contact.id, frame: frame, replyRow: replyRow, root: contact.root)
    }

    func mutate(_ frame: NIMFrame, peer: VerifiedPeer, outgoing: Bool) throws {
        let target = String(decoding: frame.body.utf8.prefix(36), as: UTF8.self)
        let body = String(decoding: frame.body.utf8.dropFirst(36), as: UTF8.self)
        let recall = frame.type == .recall
        let clear = recall ? ",mine='',theirs='',replyRow='',reactionID='',reactionRoot=''" : ""
        let condition = outgoing ? " AND status IN ('delivered','read') AND queuedID=''" : ""
        try database.run("UPDATE messages SET body=?,revision=?,recalled=?,queuedID=?,queuedRoot=?" + clear +
            " WHERE peer=? AND id=? AND outgoing=? AND deleted=0 AND recalled=0 AND revision<?" + condition,
            [.text(body), .integer(Int64(frame.timestamp)), .integer(recall ? 1 : 0), .text(outgoing ? frame.id : ""),
             .text(outgoing ? peer.root.base64EncodedString() : ""), .text(peer.id), .text(target),
             .integer(outgoing ? 1 : 0), .integer(Int64(frame.timestamp))])
        if outgoing, try database.rows("SELECT changes() AS n").first?["n"]?.integer != 1 { throw WozaiError.busy }
    }

    func nextQueued(_ peer: VerifiedPeer, events: Bool, mutations: Bool, limit: Int) throws -> NIMFrame? {
        let sql = "SELECT * FROM messages WHERE peer=? AND queuedRoot=? AND outgoing=1 AND deleted=0 AND queuedID<>'' AND length(CAST(body AS BLOB))<=?" +
            (mutations ? "" : " AND revision=0") + " ORDER BY rowid LIMIT 1"
        guard let row = try database.rows(sql, [.text(peer.id),.text(peer.root.base64EncodedString()),.integer(Int64(limit))]).first else { return nil }
        let id = row["queuedID"]!.text, body = row["body"]!.text, reply = row["replyRow"]!.text
        let revision = row["revision"]!.integer
        if revision > 0 {
            return NIMFrame(type: row["recalled"]!.integer == 1 ? .recall : .edit, id: id,
                body: row["id"]!.text + body, timestamp: UInt64(revision))
        }
        let own = reply.hasPrefix("out-")
        let prefix = events && !reply.isEmpty ? (own ? "s" : "p") + String(reply.dropFirst(own ? 4 : 3)) : ""
        return NIMFrame(type: prefix.isEmpty ? .text : .reply, id: id, body: prefix + body, timestamp: UInt64(row["time"]!.integer))
    }

    func acknowledgeQueued(peerID: String, id: String) throws {
        try database.run("UPDATE messages SET queuedID='',queuedRoot='',status=CASE WHEN status='read' THEN status ELSE 'delivered' END WHERE peer=? AND queuedID=? AND outgoing=1", [.text(peerID),.text(id)])
    }

    public func anchor(peerID: String, row: String) throws -> MessageCursor? {
        let result = try database.rows("SELECT rowid AS seq FROM messages WHERE peer=? AND id=? AND outgoing=? AND deleted=0",
                                       [.text(peerID), .text(String(row.dropFirst(row.hasPrefix("out-") ? 4 : 3))), .integer(row.hasPrefix("out-") ? 1 : 0)])
        return result.first.map { MessageCursor(sequence: $0["seq"]!.integer + 1) }
    }

    func receiveReaction(peerID: String, frame: NIMFrame) throws {
        guard frame.type == .reaction, let target = frame.reference else { throw WozaiError.protocolViolation }
        let version = SQLValue.integer(Int64(frame.timestamp))
        try database.run("UPDATE messages SET theirs=?,theirRevision=? WHERE peer=? AND id=? AND outgoing=? AND deleted=0 AND recalled=0 AND theirRevision<?",
                         [.text(target.value), version, .text(peerID), .text(target.id), .integer(target.senderOwns ? 0 : 1), version])
    }

    func toggle(_ message: ChatMessage, emoji: String, root: Data) throws -> NIMFrame {
        let key: [SQLValue] = [.text(message.peerID), .text(message.id), .integer(message.outgoing ? 1 : 0), .integer(message.cursor.sequence)]
        let whereTarget = " WHERE peer=? AND id=? AND outgoing=? AND rowid=? AND deleted=0 AND recalled=0"
        guard NIMFrame.reactions.contains(emoji),
              let row = try database.rows("SELECT mine,myRevision FROM messages" + whereTarget, key).first,
              row["myRevision"]!.integer < Int64.max else { throw WozaiError.invalidText }
        let revision = row["myRevision"]!.integer + 1
        let value = row["mine"]!.text == emoji ? "" : emoji
        let id = UUID().uuidString.lowercased()
        try database.run("UPDATE messages SET mine=?,myRevision=?,reactionID=?,reactionRoot=?" + whereTarget,
                         [.text(value), .integer(revision), .text(id), .text(root.base64EncodedString())] + key)
        return NIMFrame(type: .reaction, id: id, body: (message.outgoing ? "s" : "p") + message.id + value, timestamp: UInt64(revision))
    }

    func queuedReactions(_ peer: VerifiedPeer) throws -> [NIMFrame] {
        try database.rows("SELECT reactionID,outgoing,id,mine,myRevision FROM messages WHERE peer=? AND reactionRoot=? AND reactionID<>'' AND deleted=0 LIMIT 32",
                          [.text(peer.id), .text(peer.root.base64EncodedString())]).map { row in
            let body = (row["outgoing"]!.integer == 1 ? "s" : "p") + row["id"]!.text + row["mine"]!.text
            return NIMFrame(type: .reaction, id: row["reactionID"]!.text, body: body, timestamp: UInt64(row["myRevision"]!.integer))
        }
    }

    func acknowledgeReaction(peerID: String, id: String) throws {
        try database.run("UPDATE messages SET reactionID='',reactionRoot='' WHERE peer=? AND reactionID=? AND reactionID<>''", [.text(peerID), .text(id)])
    }

    public func search(_ query: String, peerID: String?, before: Int64 = .max) throws -> [HistoryMatch] {
        guard !query.isEmpty else { return [] }
        let scope = peerID == nil ? "" : " AND peer=?"
        var values: [SQLValue] = [.text(query), .integer(before)]
        if let peerID { values.append(.text(peerID)) }
        return try database.rows("""
            SELECT rowid AS seq,peer,id,outgoing,substr(body,max(1,instr(lower(body),lower(?))-35),150) AS snippet
            FROM messages WHERE deleted=0 AND recalled=0 AND rowid<? \(scope)
            AND instr(lower(body),lower(?))>0 ORDER BY rowid DESC LIMIT 50
            """, values + [.text(query)]).map { row in
            HistoryMatch(id: row["seq"]!.integer, peerID: row["peer"]!.text,
                         row: (row["outgoing"]!.integer == 1 ? "out-" : "in-") + row["id"]!.text,
                         snippet: row["snippet"]!.text)
        }
    }

    public func clearHistory(peerID: String, files: [String]) throws {
        try database.run("BEGIN IMMEDIATE")
        do {
            let peer = [SQLValue.text(peerID)]
            try database.run("UPDATE messages SET body='',deleted=1,queuedID='',queuedRoot='',mine='',theirs='',replyRow='',reactionID='',reactionRoot='' WHERE peer=?", peer)
            try database.run("DELETE FROM local_reads WHERE peer=?", peer)
            try database.run("DELETE FROM drafts WHERE peer=?", peer)
            try database.run("DELETE FROM photo_receipts WHERE peer=?", peer)
            for key in files { try database.run("INSERT OR IGNORE INTO hidden_files(key) VALUES(?)", [.text(key)]) }
            try database.run("COMMIT")
        } catch { try? database.run("ROLLBACK"); throw error }
    }

    public func hiddenFiles() throws -> Set<String> {
        Set(try database.rows("SELECT key FROM hidden_files").map { $0["key"]!.text })
    }

    public func deleteText(_ message: ChatMessage) throws {
        let key: [SQLValue] = [.text(message.peerID), .text(message.id)]
        // Keep the row identity for pagination and suppress replay without keeping its text.
        try database.run("BEGIN IMMEDIATE")
        do {
            try database.run("UPDATE messages SET body='',deleted=1,queuedID='',queuedRoot='',mine='',theirs='',replyRow='',reactionID='',reactionRoot='' WHERE peer=? AND id=? AND outgoing=? AND rowid=?",
                             key + [.integer(message.outgoing ? 1 : 0), .integer(message.cursor.sequence)])
            if !message.outgoing {
                try database.run("DELETE FROM local_reads WHERE peer=? AND id=lower(?)", key)
            }
            try database.run("COMMIT")
        } catch { try? database.run("ROLLBACK"); throw error }
    }

    public func setOutgoingStatus(peerID: String, id: String, status: MessageStatus) throws {
        // Socket completion cannot overwrite either a durable ACK or disconnect uncertainty.
        let condition = status == .read ? "1=1" : status == .sent ? "status='pending'" : status == .delivered ? "status!='read'" : "status NOT IN ('delivered','read')"
        try database.run("UPDATE messages SET status=? WHERE peer=? AND id=? COLLATE NOCASE AND outgoing=1 AND " + condition, [.text(status.rawValue), .text(peerID), .text(id)])
    }

    public func readReceiptsEnabled() throws -> Bool {
        try database.rows("SELECT value FROM preferences WHERE key='readReceipts'").first?["value"]?.text != "false"
    }
    public func setReadReceiptsEnabled(_ enabled: Bool) throws {
        try database.run("BEGIN IMMEDIATE")
        do {
            if !enabled { try database.run("UPDATE local_reads SET state='notified' WHERE state='pending'") }
            try database.run("INSERT INTO preferences(key,value) VALUES('readReceipts',?) ON CONFLICT(key) DO UPDATE SET value=excluded.value", [.text(enabled ? "true" : "false")])
            try database.run("COMMIT")
        } catch { try? database.run("ROLLBACK"); throw error }
    }
    public func observed(peerID: String, ids: [String]) throws {
        guard try readReceiptsEnabled(), ids.count <= 32, ids.allSatisfy({ $0.utf8.count == 36 && UUID(uuidString: $0) != nil }) else { return }
        for id in ids {
            let key: [SQLValue] = [.text(peerID), .text(id)]
            try database.run("INSERT OR IGNORE INTO local_reads(peer,id,state) SELECT peer,lower(id),'pending' FROM messages WHERE peer=? AND id=? COLLATE NOCASE AND outgoing=0 AND deleted=0", key)
            try database.run("""
                INSERT OR IGNORE INTO local_reads(peer,id,state)
                SELECT photo.peer,photo.id,'pending' FROM photo_receipts AS photo
                JOIN contacts ON contacts.id=photo.peer AND contacts.root=photo.root
                WHERE photo.peer=? AND photo.id=lower(?) AND photo.outgoing=0
                """, key)
        }
    }
    public func pendingReads(peerID: String) throws -> [String] {
        try database.rows("SELECT id FROM local_reads WHERE peer=? AND state='pending' ORDER BY rowid LIMIT 32", [.text(peerID)]).map { $0["id"]!.text }
    }
    public func read(peerID: String, ids: [String]) throws {
        for id in ids {
            try setOutgoingStatus(peerID: peerID, id: id, status: .read)
            try database.run("""
                UPDATE photo_receipts SET read=1 WHERE peer=? AND id=lower(?) AND outgoing=1
                AND root=(SELECT root FROM contacts WHERE contacts.id=photo_receipts.peer)
                """, [.text(peerID), .text(id)])
        }
    }

    public func registerPhotoReceipt(_ record: AttachmentRecord) throws {
        guard record.info.isPreviewableImage,
              record.state == (record.outgoing ? "saved" : "received") else { return }
        try database.run("INSERT OR IGNORE INTO photo_receipts(peer,root,id,outgoing) VALUES(?,?,lower(?),?)",
                         [.text(record.peerID), .blob(record.root), .text(record.id), .integer(record.outgoing ? 1 : 0)])
    }

    public func isPhotoRead(_ record: AttachmentRecord) throws -> Bool {
        try database.rows("SELECT read FROM photo_receipts WHERE peer=? AND root=? AND id=lower(?) AND outgoing=1",
                          [.text(record.peerID), .blob(record.root), .text(record.id)]).first?["read"]?.integer == 1
    }

    public func readAcknowledged(peerID: String, ids: [String]) throws {
        for id in ids { try database.run("UPDATE local_reads SET state='notified' WHERE peer=? AND id=? AND state='pending'", [.text(peerID), .text(id)]) }
    }

    public func messages(peerID: String, before: MessageCursor? = nil) throws -> [ChatMessage] {
        try messagePage(peerID: peerID, before: before).messages
    }

    public func messagePage(peerID: String, before: MessageCursor? = nil) throws -> MessagePage {
        var bindings: [SQLValue] = [.text(peerID)]
        let condition: String
        if let before {
            condition = " AND rowid<?"
            bindings.append(.integer(before.sequence))
        } else { condition = "" }
        // One lookahead row distinguishes a full oldest page from a page with older history.
        let rows = try database.rows("SELECT rowid AS sequence,* FROM messages WHERE peer=? AND deleted=0" + condition + " ORDER BY rowid DESC LIMIT 201", bindings)
        let messages = try rows.prefix(200).reversed().map { row in
            guard let status = MessageStatus(rawValue: row["status"]!.text) else { throw WozaiError.storage }
            let timestamp = UInt64(row["time"]!.integer)
            return ChatMessage(id: row["id"]!.text, peerID: peerID, body: row["body"]!.text, timestamp: timestamp, outgoing: row["outgoing"]!.integer == 1, status: status,
                               cursor: MessageCursor(sequence: row["sequence"]!.integer), replyRow: row["replyRow"]!.text,
                               edited: row["revision"]!.integer > 0, recalled: row["recalled"]!.integer == 1, queued: !row["queuedID"]!.text.isEmpty,
                               mine: row["mine"]!.text, theirs: row["theirs"]!.text)
        }
        return MessagePage(messages: messages, hasEarlier: rows.count > 200)
    }

    public func saveDraft(peerID: String, text: String) throws {
        guard text.utf8.count <= TextLimits.draft else { throw WozaiError.invalidText }
        try database.run("INSERT INTO drafts(peer,body) VALUES(?,?) ON CONFLICT(peer) DO UPDATE SET body=excluded.body", [.text(peerID), .text(text)])
    }

    public func draft(peerID: String) throws -> String {
        try database.rows("SELECT body FROM drafts WHERE peer=?", [.text(peerID)]).first?["body"]?.text ?? ""
    }
}

private enum SQLValue {
    case text(String), integer(Int64), blob(Data)
    var text: String { if case .text(let value) = self { return value }; return "" }
    var integer: Int64 { if case .integer(let value) = self { return value }; return 0 }
    var blob: Data { if case .blob(let value) = self { return value }; return Data() }
}

/// Owned exclusively by ChatStore's actor. SQLite also uses serialized connection mode.
private final class SQLiteDatabase: @unchecked Sendable {
    private var handle: OpaquePointer?
    init(url: URL) throws {
        guard sqlite3_open_v2(url.path, &handle, SQLITE_OPEN_READWRITE | SQLITE_OPEN_CREATE | SQLITE_OPEN_FULLMUTEX, nil) == SQLITE_OK else {
            if let handle { sqlite3_close(handle) }; handle = nil
            throw WozaiError.storage
        }
        sqlite3_busy_timeout(handle, 2000)
    }
    deinit { if let handle { sqlite3_close(handle) } }

    private func prepare(_ sql: String, _ values: [SQLValue]) throws -> OpaquePointer {
        var statement: OpaquePointer?
        guard sqlite3_prepare_v2(handle, sql, -1, &statement, nil) == SQLITE_OK, let statement else { throw WozaiError.storage }
        let transient = unsafeBitCast(-1, to: sqlite3_destructor_type.self)
        for (offset, value) in values.enumerated() {
            let index = Int32(offset + 1)
            let code: Int32
            switch value {
            case .text(let text):
                guard text.utf8.count <= Int(Int32.max) else { sqlite3_finalize(statement); throw WozaiError.storage }
                code = sqlite3_bind_text(statement, index, text, Int32(text.utf8.count), transient)
            case .integer(let number): code = sqlite3_bind_int64(statement, index, number)
            case .blob(let data): code = data.withUnsafeBytes { sqlite3_bind_blob(statement, index, $0.baseAddress, Int32($0.count), transient) }
            }
            guard code == SQLITE_OK else { sqlite3_finalize(statement); throw WozaiError.storage }
        }
        return statement
    }

    func run(_ sql: String, _ values: [SQLValue] = []) throws {
        let statement = try prepare(sql, values); defer { sqlite3_finalize(statement) }
        var result = sqlite3_step(statement)
        while result == SQLITE_ROW { result = sqlite3_step(statement) }
        guard result == SQLITE_DONE else { throw WozaiError.storage }
    }

    func rows(_ sql: String, _ values: [SQLValue] = []) throws -> [[String: SQLValue]] {
        let statement = try prepare(sql, values); defer { sqlite3_finalize(statement) }
        var rows = [[String: SQLValue]]()
        while true {
            let result = sqlite3_step(statement)
            if result == SQLITE_DONE { return rows }
            guard result == SQLITE_ROW else { throw WozaiError.storage }
            var row = [String: SQLValue]()
            for index in 0..<sqlite3_column_count(statement) {
                let name = String(cString: sqlite3_column_name(statement, index))
                switch sqlite3_column_type(statement, index) {
                case SQLITE_NULL: continue
                case SQLITE_INTEGER: row[name] = .integer(sqlite3_column_int64(statement, index))
                case SQLITE_BLOB:
                    let length = Int(sqlite3_column_bytes(statement, index))
                    row[name] = .blob(length > 0 ? Data(bytes: sqlite3_column_blob(statement, index)!, count: length) : Data())
                default:
                    let length = Int(sqlite3_column_bytes(statement, index))
                    guard let bytes = sqlite3_column_text(statement, index), let text = String(data: Data(bytes: bytes, count: length), encoding: .utf8) else { throw WozaiError.storage }
                    row[name] = .text(text)
                }
            }
            rows.append(row)
        }
    }
}
