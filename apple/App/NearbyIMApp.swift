import SwiftUI

@main
@MainActor
struct NearbyIMApp: App {
    @State private var model = AppModel()
    @State private var mesh = PublicMeshModel()
    #if os(macOS)
    @NSApplicationDelegateAdaptor(MacAppDelegate.self) private var appDelegate
    #else
    @UIApplicationDelegateAdaptor(MobileMessageNotifications.self) private var notifications
    #endif
    @AppStorage("appearance") private var appearance = "system"
    @AppStorage("accent") private var accent = AppAccent.purple

    private var colorScheme: ColorScheme? {
        appearance == "dark" ? .dark : appearance == "light" ? .light : nil
    }

    var body: some Scene {
        mainWindow
        #if os(macOS)
        Settings {
            NavigationStack { SettingsView() }
                .environment(model)
                .environment(mesh)
                .preferredColorScheme(colorScheme)
                .modifier(AccentTint(accent: accent))
                .frame(minWidth: 460, idealWidth: 560, minHeight: 460, idealHeight: 620)
        }
        #endif
    }

    private var mainWindow: some Scene {
        WindowGroup {
            RootView()
                #if os(macOS)
                .onAppear { appDelegate.bind(model, mesh); DockIcon.restore() }
                .task(id: model.initialized) { appDelegate.routePending() }
                #else
                .onAppear { notifications.bind(model: model, mesh: mesh) }
                .task(id: model.initialized) { if model.initialized { await notifications.handlePending() } }
                #endif
                .environment(model)
                .environment(mesh)
                .preferredColorScheme(colorScheme)
                .modifier(AccentTint(accent: accent))
        }
        #if os(macOS)
        .defaultSize(width: 940, height: 680)
        .commands {
            SidebarCommands()
            NearbyCommands()
        }
        #endif
    }
}

private struct AccentTint: ViewModifier {
    @AppStorage("appLanguage") private var language = ""
    @Environment(\.colorScheme) private var scheme
    let accent: AppAccent
    @AppStorage("vividAccent") private var vivid = false

    func body(content: Content) -> some View {
        let palette = MobilePalette(accent, scheme: scheme, vivid: vivid)
        content.tint(palette.tint).environment(\.wozaiAccent, palette.tint).environment(\.palette, palette)
            .environment(\.locale, language.isEmpty ? Locale.autoupdatingCurrent : Locale(identifier: language))

    }
}

#if os(macOS)
@MainActor
private struct NearbyCommands: Commands {
    @FocusedValue(\.findNearby) private var findNearby

    var body: some Commands {
        CommandGroup(after: .newItem) {
            Button("Find nearby devices") { findNearby?() }
                .keyboardShortcut("n", modifiers: [.command, .shift])
                .disabled(findNearby == nil)
        }
    }
}
#endif
