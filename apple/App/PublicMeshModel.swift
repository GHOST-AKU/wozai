import Foundation
import Observation
import WozaiMesh
import WozaiCore

@MainActor @Observable
final class PublicMeshModel {
    struct Message: Identifiable {
        let id: String
        let body: String
        let own: Bool
        let author: String
        let time: Date
        var state: String
        var replyID: String?
        var reactions: [String: String] = [:]
    }
    private var earlyReactions: [String: [String: String]] = [:]

    private func append(id: String, body: String, author: String, origin: String, own: Bool) {
        var content = body
        var replyID: String?
        if let parsed = QuotedText.split(body), parsed.quote.hasSuffix("〕"),
           let range = parsed.quote.range(of: " 〔", options: .backwards) {
            let suffix = parsed.quote[range.upperBound...].dropLast()
            let target = String(suffix.dropFirst(4))
            let valid = target.utf8.count == 64 && target.utf8.allSatisfy { (48...57).contains($0) || (97...102).contains($0) }
            if valid && suffix.hasPrefix("↪1m:") && (NIMFrame.reactions.contains(parsed.body) || parsed.body == "↩") {
                let value = parsed.body == "↩" ? nil : parsed.body
                if let index = messages.firstIndex(where: { $0.id == target }) {
                    if value == nil || messages[index].reactions.count < 200 || messages[index].reactions[origin] != nil {
                        messages[index].reactions[origin] = value
                    }
                } else if earlyReactions.values.reduce(0, { $0 + $1.count }) < 200 {
                    earlyReactions[target, default: [:]][origin] = value
                    if earlyReactions[target]?.isEmpty == true { earlyReactions[target] = nil }
                }
                return
            }
            if valid && suffix.hasPrefix("↩1m:") {
                replyID = target
                content = QuotedText.compose(parsed.body, replyingTo: String(parsed.quote[..<range.lowerBound]))
            }
        }
        let message = Message(id: id, body: content, own: own, author: author, time: .now, state: own ? "queued" : "received",
                              replyID: replyID, reactions: earlyReactions.removeValue(forKey: id) ?? [:])
        messages.append(message)
        if !own && (!timelineVisible || !windowActive) { onIncoming?(message) }
    }

    var starting=false
    var running=false
    var relay=false
    var neighbors=Set<String>()
    var messages:[Message]=[]
    var draft=""
    var nickname = ""
    private(set) var lastAcceptedDraft: UUID?
    var isSending: Bool { !pending.isEmpty }
    var bodyLimit: Int { MeshText.bodyLimit(nickname: nickname) }
    @ObservationIgnored var windowActive = true
    @ObservationIgnored var onIncoming: ((Message) -> Void)?
    @ObservationIgnored var timelineVisible = false
    var openFromNotification: UUID?
    var failed=false
    var sendFailed=false
    var radioCode=""
    @ObservationIgnored private var core:EmbeddedMeshCore?
    @ObservationIgnored private var radio:BluetoothMeshRadio?
    @ObservationIgnored private var reader:Task<Void,Never>?
    @ObservationIgnored private var cleanup:Task<Void,Never>?
    @ObservationIgnored private var generation=UUID()
    private struct PendingText { let body: String; let draft: String? }
    private var pending: [String: PendingText] = [:]
    @ObservationIgnored private var pendingOrder:[String]=[]
    @ObservationIgnored private var events:[String]=[]
    #if os(macOS)
    var receptionEnabled = UserDefaults.standard.bool(forKey: "public-mesh-reception-v1")
    #endif
    var coreAvailable: Bool { EmbeddedMeshCore.available }
    func canSend(_ body: String) -> Bool {
        running && pending.isEmpty && !body.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty &&
        body.utf8.count <= bodyLimit
    }
    var status:String {
        if !EmbeddedMeshCore.available { return String(appLocalized:"Mesh Core is not bundled in this build.") }
        if failed { return String(appLocalized:"Mesh stopped after an error. Diagnostics are available.") }
        if !running { return String(appLocalized:"Public reception is off") }
        if sendFailed { return String(appLocalized:"Message was not accepted. Your draft is unchanged.") }
        if radioCode == "ble_permission_denied" { return String(appLocalized:"Allow Bluetooth access in Settings.") }
        if radioCode == "ble_unavailable" { return String(appLocalized:"Bluetooth is unavailable or turned off.") }
        return String(appLocalized:"Looking for nearby devices…")
    }
    #if os(macOS)
    func enableReception() {
        guard coreAvailable else { return }
        receptionEnabled = true
        UserDefaults.standard.set(true, forKey: "public-mesh-reception-v1")
        start()
    }
    #endif
    private func start() {
        guard coreAvailable, !running, !starting else { return }
        starting=true;failed=false;sendFailed=false;relay=false;radioCode="";let token=UUID();generation=token
        let previous=cleanup
        reader=Task.detached { [weak self] in
            await previous?.value
            var created:EmbeddedMeshCore?
            do {
                try Task.checkCancellation()
                let directory=try FileManager.default.url(for:.applicationSupportDirectory,in:.userDomainMask,appropriateFor:nil,create:true)
                    .appendingPathComponent("NearbyIM/PublicMesh",isDirectory:true)
                try FileManager.default.createDirectory(at:directory,withIntermediateDirectories:true)
                var excluded=directory;var values=URLResourceValues();values.isExcludedFromBackup=true;try excluded.setResourceValues(values)
                let engine=try EmbeddedMeshCore(directory:directory);created=engine
                let accepted=await self?.adopt(engine,token:token) ?? false
                guard accepted else { engine.close();return }
                while !Task.isCancelled {
                    if let event=try await engine.nextEventAsync() { await self?.apply(event,token:token) }
                }
            } catch {
                await self?.failure(token:token)
            }
            created?.close()
        }
    }
    private func adopt(_ engine:EmbeddedMeshCore,token:UUID)->Bool {
        guard generation==token,starting else { return false };core=engine;return true
    }
    private func apply(_ event:PublicMeshEvent,token:UUID) {
        guard generation==token else { return }
        events.append(event.event+(event.reason.map { ":"+$0 } ?? ""));if events.count>64 { events.removeFirst(events.count-64) }
        switch event.event {
        case "ready":
            guard let port=event.loopbackPort else { failure(token:token);return }
            #if os(iOS)
            do {
                guard let core else { failure(token: token); return }
                try core.command(["cmd": "relay", "enabled": true])
            } catch {
                failure(token: token)
                return
            }
            #endif
            starting=false;running=true
            let adapter=BluetoothMeshRadio(corePort:port) { [weak self] code in
                Task { @MainActor in guard let self,self.generation==token else { return };self.radioCode=code }
            }
            radio=adapter;adapter.start()
        case "neighbor_up": if let peer=event.peer { neighbors.insert(peer) }
        case "neighbor_down": if let peer=event.peer { neighbors.remove(peer) }
        case "relay": relay=event.enabled ?? false
        case "queued":
            if let request=event.request, let sent=pending.removeValue(forKey:request), let id=event.id {
                pendingOrder.removeAll { $0==request }
                append(id: id, body: sent.body, author: "", origin: "local", own: true)
                if let snapshot = sent.draft, draft == snapshot {
                    draft = ""
                    lastAcceptedDraft = UUID()
                }
            }
        case "message":
            if let id=event.id,let text=event.body,!messages.contains(where:{$0.id==id}) {
                let decoded = MeshText.decode(text)
                let author = decoded.nickname ?? event.path?.first.map { String($0.prefix(12)) } ?? String(appLocalized: "Nearby device")
                append(id: id, body: decoded.body, author: author, origin: event.path?.first ?? id, own: false)
            }
        case "handed","expired":
            if let index=messages.firstIndex(where:{$0.id==event.id}) { messages[index].state=event.event }
        case "error":
            if !pendingOrder.isEmpty { pending.removeValue(forKey:pendingOrder.removeFirst()) }
            sendFailed=true
        default:break
        }
        if messages.count>200 { messages.removeFirst(messages.count-200) }
    }
    private func failure(token:UUID) { guard generation==token else { return };endRun();failed=true }
    #if os(macOS)
    func stop() {
        receptionEnabled = false
        UserDefaults.standard.removeObject(forKey: "public-mesh-reception-v1")
        endRun()
    }
    #endif
    private func endRun() {
        generation=UUID();radio?.stop();radio=nil
        let engine=core,task=reader;reader=nil;core=nil;task?.cancel()
        let previous=cleanup
        cleanup=Task.detached { await previous?.value;engine?.close();await task?.value }
        starting=false;running=false;relay=false;neighbors=[];pending=[:];pendingOrder=[]
        for index in messages.indices where messages[index].own && ["queued","handed"].contains(messages[index].state) { messages[index].state="stopped" }
    }
    func suspend() { endRun() }
    func resume() {
        #if os(iOS)
        start()
        #else
        if receptionEnabled { start() }
        #endif
    }
    @discardableResult
    func send(_ body: String, clearingDraft draftSnapshot: String? = nil) -> Bool {
        guard canSend(body), let core else { return false }
        let id = UUID().uuidString
        pending[id] = PendingText(body: body, draft: draftSnapshot)
        pendingOrder.append(id)
        sendFailed = false
        do {
            try core.command(["cmd": "send", "text": MeshText.encode(body, nickname: nickname), "ttl": 600, "hops": 4, "request": id])
            return true
        } catch {
            pending.removeValue(forKey: id)
            pendingOrder.removeAll { $0 == id }
            sendFailed = true
            return false
        }
    }

    func delete(_ id: String) { messages.removeAll { $0.id == id } }
    #if os(macOS)
    func setRelay(_ enabled:Bool) {
        do { try core?.command(["cmd":"relay","enabled":enabled]) } catch { failed=true }
    }
    #endif
    func diagnostics()->String {
        let value:[String:Any]=["schema":"nearby-mesh-apple-v1","system":ProcessInfo.processInfo.operatingSystemVersionString,
            "cpu_cores":ProcessInfo.processInfo.processorCount,"physical_memory_bytes":ProcessInfo.processInfo.physicalMemory,
            "core_bundled":EmbeddedMeshCore.available,"running":running,"starting":starting,"relay":relay,
            "authenticated_neighbors":neighbors.count,"messages":messages.count,"pending_controls":pending.count,
            "radio_status":radioCode,"events":events,
            "notes":"Public plaintext. No bodies, keys, labels, addresses or stable device identifiers. Local stream tests do not prove RF or background availability."]
        return (try? JSONSerialization.data(withJSONObject:value,options:[.prettyPrinted,.sortedKeys])).flatMap { String(data:$0,encoding:.utf8) } ?? "{}"
    }
}
