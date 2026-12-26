import AVFoundation
import SwiftUI
import WozaiCore

enum MediaStaging {
    static func makeFile(_ name: String) throws -> URL {
        let folder = URL.documentsDirectory.appending(path: "Selected media", directoryHint: .isDirectory)
            .appending(path: UUID().uuidString, directoryHint: .isDirectory)
        try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
        return folder.appendingPathComponent(name)
    }

    static func archive(_ url: URL) throws -> (URL, [String]) {
        let scoped = url.startAccessingSecurityScopedResource()
        defer { if scoped { url.stopAccessingSecurityScopedResource() } }
        let keys: Set<URLResourceKey> = [.isSymbolicLinkKey, .isDirectoryKey, .isRegularFileKey, .fileSizeKey]
        let root = try url.resourceValues(forKeys: keys)
        var failure: Error?
        guard root.isDirectory == true, root.isSymbolicLink != true,
              let files = FileManager.default.enumerator(at: url, includingPropertiesForKeys: Array(keys),
                  errorHandler: { _, error in failure = error; return false }) else { throw CocoaError(.fileReadNoPermission) }
        var size: UInt64 = 0
        var names: [String] = []
        for case let child as URL in files {
            let info = try child.resourceValues(forKeys: keys)
            guard info.isSymbolicLink != true, info.isRegularFile == true || info.isDirectory == true else {
                throw CocoaError(.fileReadUnsupportedScheme)
            }
            size += UInt64(max(0, info.fileSize ?? 0))
            guard size <= AttachmentInfo.maximumSize, names.count < 10000 else { throw CocoaError(.fileReadTooLarge) }
            names.append(child.pathComponents.dropFirst(url.pathComponents.count).joined(separator: "/"))
        }
        if let failure { throw failure }
        let zip = try makeFile(String(url.lastPathComponent.prefix(45)) + ".zip")
        var coordinationError: NSError?
        NSFileCoordinator().coordinate(readingItemAt: url, options: .forUploading, error: &coordinationError) { temporary in
            do {
                let info = try temporary.resourceValues(forKeys: keys)
                guard info.isRegularFile == true, let length = info.fileSize, length > 0,
                      UInt64(length) <= AttachmentInfo.maximumSize else { throw CocoaError(.fileReadTooLarge) }
                try FileManager.default.copyItem(at: temporary, to: zip)
            } catch { failure = error }
        }
        if let error = failure ?? coordinationError {
            try? FileManager.default.removeItem(at: zip.deletingLastPathComponent())
            throw error
        }
        return (zip, names.sorted())
    }
}

struct VoicePlayback: View {
    @Environment(AppModel.self) private var model
    let url: URL
    @State private var player: AVAudioPlayer?
    @State private var playing = false

    var body: some View {
        HStack {
            Button {
                do {
                    model.accessFile(url)
                    let audio = try player ?? AVAudioPlayer(contentsOf: url)
                    if audio.isPlaying { audio.pause() }
                    else {
                        if audio.currentTime >= audio.duration { audio.currentTime = 0 }
                        guard audio.play() else { throw CocoaError(.fileReadCorruptFile) }
                    }
                    player = audio
                    playing = audio.isPlaying
                } catch { model.show(error) }
            } label: {
                Image(systemName: playing ? "pause.circle.fill" : "play.circle.fill").font(.title)
            }
            .buttonStyle(.plain)
            .accessibilityLabel(playing ? Text("Pause") : Text("Play"))
            TimelineView(.periodic(from: .now, by: 0.25)) { _ in
                ProgressView(value: player?.currentTime ?? 0, total: max(player?.duration ?? 0, 0.01))
                Text(Duration.seconds(player?.currentTime ?? 0).formatted(.time(pattern: .minuteSecond())))
                    .monospacedDigit().font(.caption)
            }
        }
        .task(id: playing) {
            while playing && player?.isPlaying == true && !Task.isCancelled { try? await Task.sleep(for: .milliseconds(250)) }
            if !Task.isCancelled { playing = false }
        }
        .onDisappear { player?.stop(); player = nil; playing = false }
    }
}

struct VoiceRecorder: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    @Environment(\.scenePhase) private var phase
    let peerID: String
    let generation: UUID
    @State private var recorder: AVAudioRecorder?
    @State private var recording = false
    @State private var submitted = false
    @State private var authorizing = false
    @State private var failure: String?
    @State private var closed = false
    @State private var hasAudioSession = false
    private var connected: Bool {
        model.verificationGeneration == generation && model.activePeer?.id == peerID && model.connectionState == .connected
    }

    var body: some View {
        NavigationStack {
            VStack(spacing: 20) {
                Image(systemName: "waveform").font(.largeTitle).foregroundStyle(.tint)
                    .symbolEffect(.variableColor, isActive: recording)
                if let failure { Text(failure).foregroundStyle(.secondary) }
                if recording, let recorder {
                    TimelineView(.periodic(from: .now, by: 0.25)) { _ in
                        Text(Duration.seconds(recorder.currentTime).formatted(.time(pattern: .minuteSecond())))
                            .font(.title.monospacedDigit())
                    }
                    Button("Stop recording", systemImage: "stop.fill") { stop() }.buttonStyle(.borderedProminent)
                } else {
                    if let recorder { VoicePlayback(url: recorder.url).id(recorder.url) }
                    Button("Record", systemImage: "mic.fill") { Task { await start() } }
                        .disabled(authorizing || !connected).buttonStyle(.bordered)
                }
                if !connected { Text("Not connected") }
            }
            .padding(28).frame(maxWidth: 400)
            .navigationTitle("Voice message")
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    Button("Send") {
                        guard connected, let recorder, !recording, !submitted else { return }
                        submitted = true
                        model.sendFiles([recorder.url], peerID: peerID, generation: generation)
                        dismiss()
                    }.disabled(recording || authorizing || recorder == nil || !connected)
                }
            }
        }
        .presentationDetents([.medium, .large])
        .onChange(of: phase) { _, value in if value != .active { stop() } }
        .onChange(of: connected) { _, value in if !value { stop() } }
        .onDisappear {
            closed = true
            stop()
            if !submitted { discard() }
        }
        #if os(macOS)
        .frame(minWidth: 380, minHeight: 300)
        #endif
    }

    private func stop() {
        recorder?.stop()
        recording = false
        #if os(iOS)
        if hasAudioSession {
            try? AVAudioSession.sharedInstance().setActive(false, options: .notifyOthersOnDeactivation)
            hasAudioSession = false
        }
        #endif
    }

    private func discard() {
        if let recorder { try? FileManager.default.removeItem(at: recorder.url.deletingLastPathComponent()) }
        recorder = nil
    }

    @MainActor private func start() async {
        guard !authorizing else { return }
        authorizing = true
        defer { authorizing = false }
        guard await AVCaptureDevice.requestAccess(for: .audio) else {
            failure = String(appLocalized: "Allow microphone access in Settings.")
            return
        }
        guard !closed, connected else { return }
        failure = nil
        discard()
        do {
            #if os(iOS)
            let session = AVAudioSession.sharedInstance()
            try session.setCategory(.playAndRecord, options: [.defaultToSpeaker])
            try session.setActive(true)
            hasAudioSession = true
            #endif
            let url = try MediaStaging.makeFile("voice-\(Int(Date().timeIntervalSince1970)).m4a")
            let audio = try AVAudioRecorder(url: url, settings: [
                AVFormatIDKey: kAudioFormatMPEG4AAC, AVSampleRateKey: 24000,
                AVNumberOfChannelsKey: 1, AVEncoderBitRateKey: 48000
            ])
            recorder = audio
            guard audio.record() else { throw CocoaError(.fileWriteUnknown) }
            recording = true
        } catch { stop(); discard(); failure = error.localizedDescription }
    }
}
