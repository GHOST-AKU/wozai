#if os(macOS)
import AppKit
import UserNotifications
import CoreFoundation

@MainActor
final class MacAppDelegate: NSObject, NSApplicationDelegate, UNUserNotificationCenterDelegate {
    private weak var mesh: PublicMeshModel?
    private var pendingTarget: String?

    func applicationDidFinishLaunching(_ notification: Notification) {
        UNUserNotificationCenter.current().delegate = self
    }

    func bind(_ model: AppModel, _ mesh: PublicMeshModel) {
        self.model = model
        self.mesh = mesh
        model.onIncoming = { peer, frame in
            Self.post(peer.id, frame.id, peer.nickname, frame.body)
        }
        mesh.onIncoming = { message in
            Self.post("nearby", message.id, message.author, message.body)
        }
        Task { await Self.enable() }
        routePending()
    }

    static func enable(settings: Bool = false) async {
        let center = UNUserNotificationCenter.current()
        let status = await center.notificationSettings().authorizationStatus
        if status == .notDetermined { _ = try? await center.requestAuthorization(options: [.alert, .sound]) }
        else if settings, let url = URL(string: "x-apple.systempreferences:com.apple.Notifications-Settings.extension") {
            NSWorkspace.shared.open(url)
        }
    }

    private static func post(_ peer: String, _ id: String, _ title: String, _ body: String) {
        let content = UNMutableNotificationContent()
        content.title = title
        content.body = String((QuotedText.split(body)?.body ?? body).prefix(512))
        content.threadIdentifier = peer
        content.sound = .default
        let request = UNNotificationRequest(identifier: peer + "/" + id, content: content, trigger: nil)
        Task { try? await UNUserNotificationCenter.current().add(request) }
    }

    nonisolated func userNotificationCenter(_ center: UNUserNotificationCenter,
        willPresent notification: UNNotification) async -> UNNotificationPresentationOptions {
        [.banner, .list, .sound]
    }

    nonisolated func userNotificationCenter(_ center: UNUserNotificationCenter,
        didReceive response: UNNotificationResponse) async {
        let target = response.notification.request.content.threadIdentifier
        await MainActor.run {
            self.pendingTarget = target
            self.routePending()
        }
    }

    func routePending() {
        guard let target = pendingTarget, let model, model.initialized, let mesh else { return }
        pendingTarget = nil
        NSApp.activate(ignoringOtherApps: true)
        NSApp.windows.first(where: { $0.canBecomeMain })?.makeKeyAndOrderFront(nil)
        if target == "nearby" { mesh.openFromNotification = UUID() }
        else if UUID(uuidString: target) != nil { model.openConversation(target) }
    }

    weak var model: AppModel?
    private var terminationPending = false

    func applicationShouldTerminate(_ sender: NSApplication) -> NSApplication.TerminateReply {
        guard !terminationPending else { return .terminateLater }
        guard let model else { return .terminateNow }
        terminationPending = true
        let flush = model.beginDraftFlush()
        Task.detached {
            let saved: Bool
            do { try await flush.value; saved = true } catch { saved = false }
            // AppKit's termination modal loop may not service main-dispatch/MainActor tasks.
            RunLoop.main.perform(inModes: [.default, .modalPanel]) {
                MainActor.assumeIsolated {
                    if saved {
                        sender.reply(toApplicationShouldTerminate: true)
                    } else {
                        self.terminationPending = false
                        sender.reply(toApplicationShouldTerminate: false)
                        let alert = NSAlert()
                        alert.alertStyle = .warning
                        alert.messageText = String(appLocalized: "Couldn’t save drafts")
                        alert.informativeText = String(appLocalized: "NearbyIM will stay open. Check available storage and try quitting again.")
                        alert.addButton(withTitle: String(appLocalized: "OK"))
                        alert.runModal()
                    }
                }
            }
            CFRunLoopWakeUp(CFRunLoopGetMain())
        }
        // willTerminate is too late to await asynchronous SQLite writes.
        return .terminateLater
    }
}
#endif
