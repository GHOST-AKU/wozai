import SwiftUI
import WozaiCore
#if os(iOS)
import UIKit
#endif

@MainActor
struct NearbyView: View {
    @Environment(AppModel.self) private var model
    #if os(iOS)
    private enum Transport: Hashable { case lan, bluetooth }
    @Environment(\.palette) private var palette
    @State private var transport = Transport.lan
    @State private var showingNetworkDetails = false
    @State private var showingAddress = false
    #endif

    var body: some View {
        List {
            #if os(iOS)
            Section {
                Picker("Transport", selection: $transport) {
                    Text("Local network").tag(Transport.lan)
                    Text("Bluetooth").tag(Transport.bluetooth)
                }.pickerStyle(.segmented)
            }
            if transport == .lan {
                lanResults
                Section {
                    Button("Connect by address", systemImage: "network") { showingAddress = true }
                        .accessibilityIdentifier("manualAddress")
                    if !model.addresses.isEmpty || model.networkError != nil {
                        Button("Network details", systemImage: "info.circle") { showingNetworkDetails = true }
                    }
                }
            } else {
                bluetoothResults
            }
            #else
            lanReception
            lanResults
            bluetoothReception
            bluetoothResults
            networkDetails
            Section("Connect by address") { ManualConnectionFields() }
            #endif
            if model.connectionState == .connecting {
                Section {
                    ProgressView("Connecting…")
                    Button("Cancel", role: .cancel) { model.disconnect() }
                }
            } else if model.connectionState == .connected, let peer = model.activePeer {
                Section {
                    LabeledContent("Connected device") { Text(verbatim: peer.nickname) }
                    Button("Disconnect", role: .destructive) { model.disconnect() }
                }
            } else if model.connectionState == .idle, let state = model.privateStatus {
                Section { Text(verbatim: state).foregroundStyle(.secondary) }
            }
        }
        #if os(iOS)
        .modifier(PrivateRequestInset())
        .navigationTitle("Private devices")
        .navigationBarTitleDisplayMode(.inline)
        .navigationDestination(isPresented: $showingAddress) {
            Form { ManualConnectionFields() }
                .modifier(PrivateRequestInset())
                .navigationTitle("Connect by address")
                .navigationBarTitleDisplayMode(.inline)
        }
        .navigationDestination(isPresented: $showingNetworkDetails) {
            List { networkDetails }
                .modifier(PrivateRequestInset())
                .navigationTitle("Network details")
        }
        #else
        .navigationTitle("Private devices")
        #endif
    }

    #if os(macOS)
    private var lanReception: some View {
        Section {
            Toggle("Automatic reception", isOn: Binding(get: { model.discoveryEnabled }, set: { model.setDiscovery($0) }))
        } footer: {
            Text("Find devices on the local network. Reception resumes when you reopen the app.")
        }
    }
    #endif

    @ViewBuilder private var lanResults: some View {
        if model.discoveryEnabled {
            Section {
                if model.networkError != nil {
                    Label("Check local network access", systemImage: "exclamationmark.circle").foregroundStyle(.secondary)
                    Button("Try again") { model.reconnectDiscovery() }
                } else if model.nearby.isEmpty {
                    HStack { ProgressView().controlSize(.small); Text("Looking for devices…").foregroundStyle(.secondary) }
                }
                ForEach(model.nearby) { peer in
                    Button { model.connect(peer) } label: {
                        #if os(iOS)
                        deviceLabel(peer.nickname, symbol: "desktopcomputer.and.iphone")
                        #else
                        Label(peer.nickname, systemImage: "desktopcomputer.and.iphone")
                        #endif
                    }.disabled(model.busy)
                }
            } header: { Text("Nearby devices") } footer: {
                if !model.nearby.isEmpty { Text("Choose a device to start a private chat. Your device remembers it after connecting.") }
            }
        }
    }

    #if os(macOS)
    private var bluetoothReception: some View {
        Section {
            Toggle("Discover and receive over Bluetooth", isOn: Binding(get: { model.bluetoothEnabled }, set: { model.setBluetooth($0) }))
        } footer: {
            Text("Keep both apps open. Choose an Apple device below. To use Windows, select this device in WoZai’s Bluetooth LE list on Windows.")
        }
    }
    #endif

    @ViewBuilder private var bluetoothResults: some View {
        if model.bluetoothEnabled {
            Section {
                if model.bluetoothStatus == "permission" {
                    Label("Allow Bluetooth access in Settings.", systemImage: "exclamationmark.circle")
                    #if os(iOS)
                    Link("Open Settings", destination: URL(string: UIApplication.openSettingsURLString)!)
                    #endif
                }
                else if model.bluetoothStatus == "unavailable" { Text("Bluetooth is unavailable or turned off.") }
                else if model.bluetoothStatus.hasSuffix("failed") { Text("Bluetooth connection failed. Keep both apps open and try again.") }
                else if model.bluetoothNearby.isEmpty {
                    Label("Looking for Apple devices…", systemImage: "antenna.radiowaves.left.and.right")
                    Text("If nothing appears, open WoZai on the other Apple device and turn on Bluetooth reception there.")
                        .font(.footnote).foregroundStyle(.secondary)
                }
                ForEach(model.bluetoothNearby) { peer in
                    Button { model.connect(peer) } label: {
                        #if os(iOS)
                        deviceLabel(peer.name, symbol: "antenna.radiowaves.left.and.right")
                        #else
                        Label(peer.name, systemImage: "antenna.radiowaves.left.and.right")
                        #endif
                    }.disabled(model.busy)
                }
            } header: { Text("Nearby devices") } footer: {
                Text("A new device asks for permission before chatting. Use the safety code in the conversation to verify its identity.")
            }
        }
    }

    #if os(iOS)
    private func deviceLabel(_ name: String, symbol: String) -> some View {
        HStack(spacing: 12) {
            Image(systemName: symbol).font(.headline).foregroundStyle(palette.ink)
                .frame(width: 40, height: 40).background(palette.fill, in: Circle())
                .accessibilityHidden(true)
            Text(verbatim: name).font(.body.weight(.medium)).foregroundStyle(.primary)
            Spacer(minLength: 8)
            Image(systemName: "arrow.up.right").accessibilityHidden(true)
        }
        .padding(.vertical, 4).contentShape(Rectangle())
    }
    #endif

    @ViewBuilder private var networkDetails: some View {
        if !model.addresses.isEmpty {
            Section("Your addresses") {
                ForEach(model.addresses, id: \.self) { Text(verbatim: $0).font(.callout.monospaced()).textSelection(.enabled) }
            }
        }
        if let error = model.networkError {
            Section {
                Label("Check local network access", systemImage: "exclamationmark.triangle")
                Text("Allow NearbyIM to access the local network in System Settings, and check that devices can reach each other.")
                Text(verbatim: error).font(.caption).foregroundStyle(.secondary).textSelection(.enabled)
            }
        }
    }
}

@MainActor
private struct ManualConnectionFields: View {
    @Environment(AppModel.self) private var model
    @State private var host = ""
    @State private var port = ""
    private enum AddressField: Hashable { case host, port }
    @FocusState private var focus: AddressField?

    var body: some View {
        TextField("IP address or .local name", text: $host)
            .autocorrectionDisabled()
            .focused($focus, equals: .host)
            #if os(iOS)
            .textInputAutocapitalization(.never)
            .keyboardType(.URL)
            #endif
            .accessibilityIdentifier("manualHost")
        TextField("Port", text: $port)
            .focused($focus, equals: .port)
            #if os(iOS)
            .keyboardType(.numberPad)
            #endif
            .accessibilityIdentifier("manualPort")
        Button("Connect") {
            focus = nil
            model.connect(host: host, port: port)
        }
        .disabled(model.busy || host.isEmpty || port.isEmpty)
        .accessibilityIdentifier("manualConnect")
        .onDisappear { focus = nil }
    }
}
