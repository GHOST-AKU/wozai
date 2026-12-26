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
                .frame(minWidth: 420, idealWidth: 480)
        }
        #endif
    }

    private var mainWindow: some Scene {
        WindowGroup {
            RootView()
                #if os(macOS)
                .onAppear { appDelegate.model = model }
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
    @Environment(\.colorScheme) private var scheme
    let accent: AppAccent
    #if os(iOS)
    @AppStorage("vividAccent") private var vivid = false
    #endif

    func body(content: Content) -> some View {
        #if os(iOS)
        let palette = MobilePalette(accent, scheme: scheme, vivid: vivid)
        content.tint(palette.tint).environment(\.wozaiAccent, palette.tint).environment(\.palette, palette)
        #else
        content.tint(accent.color(scheme)).environment(\.wozaiAccent, accent.color(scheme))
        #endif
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
