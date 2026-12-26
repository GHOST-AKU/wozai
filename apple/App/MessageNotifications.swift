#if os(iOS)
import SwiftUI
import UIKit
import UserNotifications
import WozaiCore

@MainActor
final class MobileMessageNotifications: NSObject, UIApplicationDelegate, UNUserNotificationCenterDelegate {
    private static let privateCategory = "wozai.private-message"
    private static let nearbyCategory = "wozai.nearby-message"
    private static let reply = "wozai.reply"
    private static let read = "wozai.read"
    private weak var model: AppModel?
    private weak var mesh: PublicMeshModel?
    private var pending: Response?

    private struct Response: Sendable {
        let target: String
        let id: String?
        let generation: String?
        let action: String
        let text: String?
    }

    func application(_ application: UIApplication, didFinishLaunchingWithOptions launchOptions: [UIApplication.LaunchOptionsKey: Any]? = nil) -> Bool {
        let center = UNUserNotificationCenter.current()
        center.delegate = self
        let reply = UNTextInputNotificationAction(identifier: Self.reply, title: String(appLocalized: "Reply"),
            options: [.authenticationRequired, .foreground], textInputButtonTitle: String(appLocalized: "Send"),
            textInputPlaceholder: String(appLocalized: "Message"))
        let read = UNNotificationAction(identifier: Self.read, title: String(appLocalized: "Mark as read"),
                                        options: [.authenticationRequired, .foreground])
        center.setNotificationCategories([
            UNNotificationCategory(identifier: Self.privateCategory, actions: [reply, read], intentIdentifiers: [],
                                   hiddenPreviewsBodyPlaceholder: String(appLocalized: "New private message"), options: []),
            UNNotificationCategory(identifier: Self.nearbyCategory, actions: [reply], intentIdentifiers: [],
                                   hiddenPreviewsBodyPlaceholder: String(appLocalized: "New Nearby message"), options: [])
        ])
        return true
    }

    func bind(model: AppModel, mesh: PublicMeshModel) {
        self.model = model
        self.mesh = mesh
        model.onIncoming = { [weak model] peer, frame in
            guard let model else { return }
            Self.post(target: peer.id, id: frame.id, title: peer.nickname, body: frame.body,
                      generation: model.generation(for: peer.id)?.uuidString)
        }
        mesh.onIncoming = { message in
            Self.post(target: "nearby", id: message.id, title: String(appLocalized: "Nearby"),
                      body: message.author + ": " + (QuotedText.split(message.body)?.body ?? message.body))
        }
    }

    static func enable() async {
        let center = UNUserNotificationCenter.current()
        let status = await center.notificationSettings().authorizationStatus
        if status == .notDetermined { _ = try? await center.requestAuthorization(options: [.alert, .sound]) }
        else if let url = URL(string: UIApplication.openNotificationSettingsURLString) { await UIApplication.shared.open(url) }
    }

    private static func post(target: String, id: String, title: String, body: String, generation: String? = nil) {
        let content = UNMutableNotificationContent()
        content.title = title
        content.body = String((QuotedText.split(body)?.body ?? body).prefix(512))
        content.sound = .default
        content.threadIdentifier = target
        content.categoryIdentifier = target == "nearby" ? nearbyCategory : privateCategory
        var route = ["target": target, "message": id]
        route["generation"] = generation
        content.userInfo = route
        let request = UNNotificationRequest(identifier: "\(target)/\(id)", content: content, trigger: nil)
        Task { try? await UNUserNotificationCenter.current().add(request) }
    }

    static func clear(_ target: String) {
        Task {
            let center = UNUserNotificationCenter.current()
            let delivered = await center.deliveredNotifications()
            center.removeDeliveredNotifications(withIdentifiers: delivered.filter {
                $0.request.content.threadIdentifier == target
            }.map { $0.request.identifier })
        }
    }

    nonisolated func userNotificationCenter(_ center: UNUserNotificationCenter,
                                            willPresent notification: UNNotification) async -> UNNotificationPresentationOptions {
        let target = notification.request.content.threadIdentifier
        return await presentation(for: target)
    }

    private func presentation(for target: String) -> UNNotificationPresentationOptions {
        if target == "nearby" ? mesh?.timelineVisible == true : model?.isViewing(peerID: target) == true { return [] }
        return [.banner, .list, .sound]
    }

    nonisolated func userNotificationCenter(_ center: UNUserNotificationCenter, didReceive response: UNNotificationResponse) async {
        let content = response.notification.request.content
        guard let target = content.userInfo["target"] as? String else { return }
        let action = Response(target: target, id: content.userInfo["message"] as? String, generation: content.userInfo["generation"] as? String,
                              action: response.actionIdentifier,
                              text: (response as? UNTextInputNotificationResponse)?.userText)
        await receive(action)
    }

    func handlePending() async {
        guard let pending else { return }
        self.pending = nil
        await receive(pending)
    }

    private func receive(_ response: Response) async {
        guard let model, let mesh, model.initialized else { pending = response; return }
        if response.target == "nearby" {
            if let text = response.text, !mesh.send(text) {
                let candidate = mesh.draft.isEmpty ? text : mesh.draft + "\n\n" + text
                mesh.draft = candidate
                mesh.openFromNotification = UUID()
            } else if response.action == UNNotificationDefaultActionIdentifier { mesh.openFromNotification = UUID() }
            return
        }
        guard UUID(uuidString: response.target) != nil, await model.hasConversation(response.target) else { return }
        if response.action == Self.read, let id = response.id {
            await model.markNotificationRead(peerID: response.target, id: id)
        } else if let text = response.text {
            if let generation = model.generation(for: response.target), response.generation == generation.uuidString,
               await model.send(text, peerID: response.target) { return }
            _ = await model.appendToDraft(text, peerID: response.target)
            model.openConversation(response.target)
        } else if response.action == UNNotificationDefaultActionIdentifier {
            model.openConversation(response.target)
        }
    }
}
#endif
